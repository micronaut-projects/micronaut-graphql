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
package io.micronaut.graphql

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLError
import graphql.schema.Coercing
import graphql.schema.DataFetcher
import graphql.schema.GraphQLScalarType
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A request is answered whatever the application throws while it runs: an {@link Error} too, and
 * one that Reactor takes for fatal, such as a {@link LinkageError}, which it throws rather than
 * signals.
 */
class RequestCompletionSpec extends Specification {

    static final String SPEC = "RequestCompletionSpec"
    static final List<Error> ERRORS = [new AssertionError("unexpected"), new NoClassDefFoundError("example/Missing")]

    /**
     * The subscriptions whose source of events throws, or cannot be cancelled once an event failed.
     */
    static final List<List<String>> SOURCES = [
            ["source, as it is subscribed to,", "subscription { unsubscribable }"],
            ["source, once it is subscribed to,", "subscription { halfSubscribed }"],
            ["source, as it is asked for events,", "subscription { unrequestable }"],
            ["source, as it is cancelled for an event that cannot be written,", "subscription { uncancellable }"],
            ["source, as it is cancelled for an event whose exception handler failed,", "subscription { uncancellableFailing { value } }"],
    ]

    static volatile Error thrown

    /**
     * Counted down as the source of {@code subscription { observed }} is cancelled.
     */
    static volatile CountDownLatch cancelled

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
            "spec.name"               : SPEC,
            "spec.failing"            : true,
            "graphql.http.sse.enabled": true,
    ])

    @Shared
    @AutoCleanup
    HttpClient httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)

    void "a JSON request whose #what throws a #error.class.simpleName is answered with a server error"() {
        given:
        thrown = error

        when:
        HttpResponse<String> response = post([query: query], "application/json")

        then:
        response.code() == 500

        where:
        [[what, query], error] << [[["interceptor", "{ intercepted }"], ["value", "{ unwritable }"], ["exception handler", "{ failing { value } }"]], ERRORS].combinations()
    }

    void "an event stream whose #what throws a #error.class.simpleName ends with an error and a complete event"() {
        given:
        thrown = error

        when:
        String body = post([query: query], "text/event-stream").body()

        then:
        body.contains('data: {"errors":[{"message":"Internal server error"}]}')
        body.endsWith("event: complete\ndata:\n\n")

        where:
        [[what, query], error] << [[["value", "{ unwritable }"], ["event", "subscription { unwritable }"], ["exception handler", "subscription { failing { value } }"]] + SOURCES, ERRORS].combinations()
    }

    private HttpResponse<String> post(Map<String, Object> body, String accept) {
        try {
            return Flux.from(httpClient.exchange(HttpRequest.POST("/graphql", body).accept(accept), String))
                    .next().toFuture().get(3, TimeUnit.SECONDS)
        } catch (ExecutionException e) {
            if (e.cause instanceof HttpClientResponseException) {
                return (HttpResponse<String>) ((HttpClientResponseException) e.cause).response
            }
            throw e
        }
    }

    @Singleton
    @Requires(property = "spec.failing")
    static class FailingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            if (request.document.contains("intercepted")) {
                throw thrown
            }
            return chain.proceed(request)
        }
    }

    @Singleton
    @Requires(property = "spec.failing")
    static class FailingExceptionHandler implements GraphQLExceptionHandler<IllegalStateException> {
        @Override
        GraphQLError handle(IllegalStateException exception, GraphQLError error) {
            throw thrown
        }
    }

    /**
     * A value that cannot be written to JSON.
     */
    static class Unwritable extends AbstractMap<String, Object> {
        @Override
        Set<Map.Entry<String, Object>> entrySet() {
            // qualified, as a property of a map is one of its entries
            throw RequestCompletionSpec.thrown
        }

        @Override
        int hashCode() {
            return 1
        }

        @Override
        boolean equals(Object other) {
            return this.is(other)
        }

        @Override
        String toString() {
            return "unwritable"
        }
    }

    /**
     * A source that gives an event, if it has one, on another thread, and that cannot be cancelled.
     */
    static class UncancellableSource implements Publisher<Object> {
        private final Object event

        UncancellableSource(Object event) {
            this.event = event
        }

        @Override
        void subscribe(Subscriber<? super Object> subscriber) {
            AtomicBoolean given = new AtomicBoolean(event == null)
            subscriber.onSubscribe(new Subscription() {
                @Override
                void request(long n) {
                    if (given.compareAndSet(false, true)) {
                        CompletableFuture.runAsync { subscriber.onNext(event) }
                    }
                }

                @Override
                void cancel() {
                    throw RequestCompletionSpec.thrown
                }
            })
        }
    }

    @Factory
    @Requires(property = "spec.failing")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                scalar Any
                type Query { hello: String, intercepted: String, unwritable: Any, failing: Failing }
                type Subscription {
                    unwritable: Any, failing: Failing, unsubscribable: String, halfSubscribed: String, unrequestable: String
                    uncancellable: Any, uncancellableFailing: Failing, quiet: String, observed: String
                }
                type Failing { value: String }
            """)
            def any = GraphQLScalarType.newScalar().name("Any").coercing(new Coercing<Object, Object>() {
                @Override
                Object serialize(Object value) {
                    return value
                }
            }).build()
            // each event is given on another thread, after the subscription has started
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .scalar(any)
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            .dataFetcher("unwritable", { new Unwritable() } as DataFetcher)
                            .dataFetcher("failing", { [:] } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("unwritable", { Flux.just(new Unwritable()).delayElements(Duration.ofMillis(10)) } as DataFetcher)
                            .dataFetcher("failing", { Flux.just([:]).delayElements(Duration.ofMillis(10)) } as DataFetcher)
                            .dataFetcher("unsubscribable", { { Subscriber<Object> subscriber -> throw thrown } as Publisher } as DataFetcher)
                            .dataFetcher("halfSubscribed", { Flux.create { throw thrown } } as DataFetcher)
                            .dataFetcher("unrequestable", { Flux.generate { throw thrown } } as DataFetcher)
                            .dataFetcher("uncancellable", { new UncancellableSource(new Unwritable()) } as DataFetcher)
                            .dataFetcher("uncancellableFailing", { new UncancellableSource([:]) } as DataFetcher)
                            .dataFetcher("quiet", { new UncancellableSource(null) } as DataFetcher)
                            .dataFetcher("observed", { Flux.never().doOnCancel { cancelled.countDown() } } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Failing")
                            .dataFetcher("value", { throw new IllegalStateException("failed") } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
