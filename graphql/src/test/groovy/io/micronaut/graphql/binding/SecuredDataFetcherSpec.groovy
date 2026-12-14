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
package io.micronaut.graphql.binding

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.security.GraphQLRolesResolver
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class SecuredDataFetcherSpec extends Specification {

    static final AccessRule ADMIN = new AccessRule(false, false, false, Set.of("ADMIN"))

    static final String SDL = '''
        type Query { first: String second: String }
        type Subscription { ticks: Tick }
        type Tick { n: Int secret: String }
        '''

    void "the roles are found once for the fields of an operation, even when they are fetched at the same time"() {
        given:
        AtomicInteger calls = new AtomicInteger()
        CountDownLatch bothLooking = new CountDownLatch(2)
        AtomicInteger waited = new AtomicInteger()
        GraphQLRolesResolver resolver = { request, context ->
            calls.incrementAndGet()
            return ["ADMIN"]
        } as GraphQLRolesResolver
        DataFetcher<?> secret = { env -> "secret" } as DataFetcher
        // each field calls the secured fetcher on a thread of its own, once both threads run
        Closure<DataFetcher<?>> onItsOwnThread = { DataFetcher<?> secured ->
            { env ->
                CompletableFuture.supplyAsync {
                    bothLooking.countDown()
                    if (bothLooking.await(5, TimeUnit.SECONDS)) {
                        waited.incrementAndGet()
                    }
                    secured.get(env)
                }
            } as DataFetcher
        }
        GraphQL graphQL = graphQL({ request, context ->
            // the lookup is slow, so that the other field asks while it runs
            Thread.sleep(200)
            resolver.roles(request, context)
        } as GraphQLRolesResolver, [Query: [first: secret, second: secret]], onItsOwnThread)

        when:
        ExecutionResult result = graphQL.execute(input("{ first second }"))

        then:
        result.errors.isEmpty()
        result.data == [first: "secret", second: "secret"]
        waited.get() == 2
        calls.get() == 1
    }

    void "each event of a subscription finds the roles again, so that a revoked role takes effect, though the events are one object"() {
        given:
        List<List<String>> answers = [["ADMIN"], ["USER"]]
        AtomicInteger calls = new AtomicInteger()
        GraphQLRolesResolver resolver = { request, context ->
            answers[Math.min(calls.getAndIncrement(), answers.size() - 1)]
        } as GraphQLRolesResolver
        Map<String, Object> tick = [n: 1]
        GraphQL graphQL = graphQL(resolver, [
                Subscription: [ticks: { env -> Flux.just(tick, tick) } as DataFetcher],
                Tick        : [secret: { env -> "secret" } as DataFetcher]
        ], null)

        when:
        ExecutionResult result = graphQL.execute(input("subscription { ticks { n secret } }"))
        List<ExecutionResult> events = Flux.from((Publisher<ExecutionResult>) result.data).collectList().block()

        then: "the first event is resolved with the user's roles, the second after the role was revoked"
        events.size() == 2
        events[0].data == [ticks: [n: 1, secret: "secret"]]
        events[0].errors.isEmpty()
        events[1].data == [ticks: [n: 1, secret: null]]
        events[1].errors*.message == ["Forbidden"]
        calls.get() == 2
    }

    /**
     * A GraphQL whose fields are secured for the ADMIN role, except the subscribed field.
     */
    private static GraphQL graphQL(GraphQLRolesResolver resolver, Map<String, Map<String, DataFetcher<?>>> fetchers,
                                   Closure<DataFetcher<?>> wrap) {
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()
        fetchers.each { type, fields ->
            TypeRuntimeWiring.Builder typeWiring = TypeRuntimeWiring.newTypeWiring(type)
            fields.each { name, fetcher ->
                DataFetcher<?> secured = type == "Subscription" ? fetcher : new SecuredDataFetcher(ADMIN, resolver, fetcher)
                typeWiring.dataFetcher(name, wrap == null ? secured : wrap(secured))
            }
            wiring.type(typeWiring)
        }
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring.build())).build()
    }

    private static ExecutionInput input(String query) {
        return ExecutionInput.newExecutionInput(query)
                .graphQLContext([(GraphQLRequest): GraphQLRequest.builder(query).build()])
                .build()
    }
}
