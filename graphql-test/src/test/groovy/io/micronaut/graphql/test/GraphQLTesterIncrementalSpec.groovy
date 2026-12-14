/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.graphql.test

import graphql.ExecutionInput
import graphql.GraphQL
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Requires
import io.micronaut.http.client.HttpClient
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.dataloader.DataLoaderRegistry
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GraphQLTesterIncrementalSpec extends Specification {

    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
            "spec.name"                            : "GraphQLTesterIncrementalSpec",
            "graphql.execution.incremental.enabled": true,
    ])

    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    State state = server.applicationContext.getBean(State)

    @Unroll
    void "taking only the initial result cancels the deferred fragments and releases the registry #transport"() {
        given:
        JsonMapper jsonMapper = server.applicationContext.getBean(JsonMapper)
        GraphQLTester tester = transport == "in process"
                ? server.applicationContext.getBean(GraphQLTester)
                : GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)

        when:
        List<GraphQLTester.Response> responses = tester.document('{ hello ... @defer { slow } }').executeIncremental().take(1)

        then:
        responses*.toMap() == [[data: [hello: "world"], hasNext: true]]
        // the server learns that an HTTP client went away only once the client closes the
        // connection, which the HTTP client does some seconds after the body is closed; the
        // deferred field would end on its own only after 30 seconds
        new PollingConditions(timeout: transport == "in process" ? 5 : 20).eventually {
            assert state.registries.size() == 1
            assert state.registries[0].closed
            assert state.inputs.size() == 1
            assert state.inputs[0].cancelled
        }

        cleanup:
        state.release.countDown()

        where:
        transport << ["in process", "over HTTP"]
    }

    void "a request runs as an incremental request of a transport of its own, which fails it with headers it cannot send"() {
        given:
        JsonMapper jsonMapper = server.applicationContext.getBean(JsonMapper)
        List<Map<String, String>> sent = new CopyOnWriteArrayList<>()
        GraphQLTransport transport = new GraphQLTransport() {
            @Override
            CompletableFuture<Map<String, Object>> execute(io.micronaut.graphql.GraphQLRequest request) {
                CompletableFuture.completedFuture([data: [via: "execute"]] as Map<String, Object>)
            }

            @Override
            org.reactivestreams.Publisher<Map<String, Object>> executeSubscription(io.micronaut.graphql.GraphQLRequest request) {
                reactor.core.publisher.Flux.just([data: [via: "subscription"]] as Map<String, Object>)
            }

            @Override
            org.reactivestreams.Publisher<Map<String, Object>> executeIncremental(io.micronaut.graphql.GraphQLRequest request) {
                reactor.core.publisher.Flux.just([data: [via: "incremental"], hasNext: false] as Map<String, Object>)
            }
        }
        GraphQLTester tester = GraphQLTester.create(transport, jsonMapper)

        when:
        List<GraphQLTester.Response> responses = tester.document('{ hello ... @defer { slow } }').executeIncremental().take(1)

        then:
        responses*.toMap() == [[data: [via: "incremental"], hasNext: false]]

        when: "the transport does not implement the method with headers"
        tester.document('{ hello ... @defer { slow } }').header("X-Request-Id", "123").executeIncremental().take(1)

        then: "the request is not sent without them"
        UnsupportedOperationException e = thrown()
        e.message.contains("cannot send headers")

        cleanup:
        state.release.countDown()
    }

    void "a request with headers over HTTP sends them with its incremental request"() {
        given:
        JsonMapper jsonMapper = server.applicationContext.getBean(JsonMapper)
        GraphQLTester tester = GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)
        state.release.countDown()

        when:
        List<GraphQLTester.Response> responses = tester.document('{ hello ... @defer { slow } }')
                .header("X-Request-Id", "123")
                .executeIncremental()
                .take(2)

        then:
        responses*.toMap() == [
                [data: [hello: "world"], hasNext: true],
                [incremental: [[path: [], data: [slow: "late"]]], hasNext: false],
        ]
        state.requestIds == ["123"]
    }

    static class ClosingRegistry extends DataLoaderRegistry {
        volatile boolean closed

        void close() {
            closed = true
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLTesterIncrementalSpec")
    static class State {
        final List<ClosingRegistry> registries = new CopyOnWriteArrayList<>()
        final List<ExecutionInput> inputs = new CopyOnWriteArrayList<>()
        final CountDownLatch release = new CountDownLatch(1)
        final List<String> requestIds = new CopyOnWriteArrayList<>()
    }

    /**
     * Records the X-Request-Id header of each HTTP request.
     */
    @Singleton
    @Requires(property = "spec.name", value = "GraphQLTesterIncrementalSpec")
    static class RequestIdRecorder implements io.micronaut.graphql.GraphQLInterceptor {
        private final State state

        RequestIdRecorder(State state) {
            this.state = state
        }

        @Override
        java.util.concurrent.CompletionStage<graphql.ExecutionResult> intercept(io.micronaut.graphql.GraphQLRequest request, Chain chain) {
            request.httpRequest?.headers?.get("X-Request-Id")?.with { state.requestIds.add(it) }
            chain.proceed(request)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLTesterIncrementalSpec")
    static class InputRecorder implements Instrumentation {
        private final State state

        InputRecorder(State state) {
            this.state = state
        }

        @Override
        InstrumentationState createState(InstrumentationCreateStateParameters parameters) {
            state.inputs.add(parameters.executionInput)
            null
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLTesterIncrementalSpec")
    static class SchemaFactory {

        @Prototype
        @Bean(preDestroy = "close")
        ClosingRegistry registry(State state) {
            def registry = new ClosingRegistry()
            state.registries.add(registry)
            registry
        }

        @Bean
        @Singleton
        GraphQL graphQL(State state) {
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            .dataFetcher("slow", { env ->
                                CompletableFuture.supplyAsync {
                                    state.release.await(30, TimeUnit.SECONDS)
                                    "late"
                                }
                            } as DataFetcher))
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { hello: String slow: String }"), wiring)).build()
        }
    }
}
