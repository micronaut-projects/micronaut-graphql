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
import graphql.GraphqlErrorBuilder
import graphql.execution.DataFetcherResult
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.security.GraphQLRolesResolver
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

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

    void "a subscription ends when the roles of an event cannot be found for a #error.class.simpleName"() {
        given:
        AtomicInteger calls = new AtomicInteger()
        GraphQLRolesResolver resolver = { request, context ->
            if (calls.incrementAndGet() > 1) {
                throw error
            }
            ["ADMIN"]
        } as GraphQLRolesResolver
        GraphQL graphQL = graphQL(resolver, [
                Subscription: [ticks: { env -> Flux.just([n: 1]).delayElements(Duration.ofMillis(10)) } as DataFetcher]
        ], null, true)

        when:
        ExecutionResult result = graphQL.execute(input("subscription { ticks { n } }"))
        def events = Flux.from((Publisher<ExecutionResult>) result.data).collectList().toFuture()
        events.get(1, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause.is(error) || e.cause.cause.is(error)

        where:
        error << [new AssertionError("unexpected"), new NoClassDefFoundError("example/Missing")]
    }

    void "the rule of the subscribed field is checked again for each event, and a failed check ends the subscription"() {
        given:
        List<List<String>> answers = [["ADMIN"], ["ADMIN"], ["USER"], ["ADMIN"]]
        AtomicInteger calls = new AtomicInteger()
        GraphQLRolesResolver resolver = { request, context ->
            answers[Math.min(calls.getAndIncrement(), answers.size() - 1)]
        } as GraphQLRolesResolver
        AtomicInteger cancelled = new AtomicInteger()
        GraphQL graphQL = graphQL(resolver, [
                Subscription: [ticks: { env -> Flux.just([n: 1], [n: 2], [n: 3]).doOnCancel { cancelled.incrementAndGet() } } as DataFetcher]
        ], null, true)

        when:
        ExecutionResult result = graphQL.execute(input("subscription { ticks { n } }"))
        List<ExecutionResult> events = Flux.from((Publisher<ExecutionResult>) result.data).collectList().block()

        then: "the roles are found when it subscribes and before each event; the second event finds the role revoked"
        events.size() == 2
        events[0].data == [ticks: [n: 1]]
        events[0].errors.isEmpty()
        events[1].data == [ticks: null]
        events[1].errors*.message == ["Forbidden"]
        events[1].errors*.errorType == [GraphQLErrorType.FORBIDDEN]
        events[1].errors[0].path == ["ticks"]

        and: "the subscription ended: the source was cancelled, and the third event was not checked"
        cancelled.get() == 1
        calls.get() == 3
    }

    void "a failed check ends the subscription though cancelling its source throws a #error.class.simpleName"() {
        given:
        AtomicInteger calls = new AtomicInteger()
        GraphQLRolesResolver resolver = { request, context -> calls.getAndIncrement() == 0 ? ["ADMIN"] : ["USER"] } as GraphQLRolesResolver
        GraphQL graphQL = graphQL(resolver, [
                Subscription: [ticks: { env ->
                    Flux.create { sink -> sink.onCancel { throw error }.next([n: 1]) }
                } as DataFetcher]
        ], null, true)

        when:
        ExecutionResult result = graphQL.execute(input("subscription { ticks { n } }"))
        def events = Flux.from((Publisher<ExecutionResult>) result.data).collectList().toFuture().get(1, TimeUnit.SECONDS)

        then:
        events*.data == [[ticks: null]]
        events[0].errors*.errorType == [GraphQLErrorType.FORBIDDEN]

        where:
        error << [new IllegalStateException("cannot be cancelled"), new NoClassDefFoundError("example/Missing")]
    }

    void "a subscribed field whose stream is given later is checked for each event too"() {
        given:
        List<List<String>> answers = [["ADMIN"], null]
        AtomicInteger calls = new AtomicInteger()
        GraphQLRolesResolver resolver = { request, context ->
            answers[Math.min(calls.getAndIncrement(), answers.size() - 1)]
        } as GraphQLRolesResolver
        GraphQL graphQL = graphQL(resolver, [
                Subscription: [ticks: { env -> CompletableFuture.completedFuture(Flux.just([n: 1])) } as DataFetcher]
        ], null, true)

        when:
        ExecutionResult result = graphQL.execute(input("subscription { ticks { n } }"))
        List<ExecutionResult> events = Flux.from((Publisher<ExecutionResult>) result.data).collectList().block()

        then:
        events.size() == 1
        events[0].data == [ticks: null]
        events[0].errors*.errorType == [GraphQLErrorType.UNAUTHORIZED]
    }

    void "a subscribed field whose stream is the data of a result is checked for each event too, and the result keeps its errors"() {
        given:
        List<List<String>> answers = [["ADMIN"], ["ADMIN"], ["USER"]]
        AtomicInteger calls = new AtomicInteger()
        GraphQLRolesResolver resolver = { request, context ->
            answers[Math.min(calls.getAndIncrement(), answers.size() - 1)]
        } as GraphQLRolesResolver
        GraphQL graphQL = graphQL(resolver, [
                Subscription: [ticks: { env ->
                    DataFetcherResult.newResult()
                            .data(Flux.just([n: 1], [n: 2], [n: 3]))
                            .error(GraphqlErrorBuilder.newError(env).message("The first ticks are missing").build())
                            .build()
                } as DataFetcher]
        ], null, true)

        when:
        ExecutionResult result = graphQL.execute(input("subscription { ticks { n } }"))
        List<ExecutionResult> events = Flux.from((Publisher<ExecutionResult>) result.data).collectList().block()

        then:
        result.errors*.message == ["The first ticks are missing"]
        events*.data == [[ticks: [n: 1]], [ticks: null]]
        events[1].errors*.message == ["Forbidden"]
    }

    void "a subscribed field that gives no stream is not checked again: #given"() {
        given:
        AtomicInteger calls = new AtomicInteger()
        GraphQLRolesResolver resolver = { request, context ->
            calls.incrementAndGet()
            ["ADMIN"]
        } as GraphQLRolesResolver
        AtomicReference<Object> fetched = new AtomicReference<>()
        GraphQL graphQL = graphQL(resolver, [Subscription: [ticks: { env -> result } as DataFetcher]], { DataFetcher<?> secured ->
            { env ->
                fetched.set(secured.get(env))
                fetched.get()
            } as DataFetcher
        }, true)

        when:
        ExecutionResult executed = graphQL.execute(input("subscription { ticks { n } }"))

        then:
        executed.data == null
        fetched.get().is(result)
        calls.get() == 1

        where:
        given         | result
        "null"        | null
        "only errors" | DataFetcherResult.newResult().error(GraphqlErrorBuilder.newError().message("No ticks").build()).build()
    }

    void "cancelling the stage of a subscribed field whose stream is given later cancels the stage its fetcher returned"() {
        given:
        CompletableFuture<Publisher<Object>> source = new CompletableFuture<>()
        AtomicReference<CompletableFuture<?>> checked = new AtomicReference<>()
        GraphQL graphQL = graphQL({ request, context -> ["ADMIN"] } as GraphQLRolesResolver, [
                Subscription: [ticks: { env -> source } as DataFetcher]
        ], { DataFetcher<?> secured ->
            { env ->
                CompletableFuture<?> stage = secured.get(env) as CompletableFuture<?>
                checked.set(stage)
                stage
            } as DataFetcher
        }, true)

        when: "the operation is cancelled while the stream is not yet given"
        graphQL.executeAsync(input("subscription { ticks { n } }"))
        checked.get().cancel(false)

        then:
        source.cancelled
    }

    /**
     * A GraphQL whose fields are secured for the ADMIN role, except the subscribed field.
     */
    private static GraphQL graphQL(GraphQLRolesResolver resolver, Map<String, Map<String, DataFetcher<?>>> fetchers,
                                   Closure<DataFetcher<?>> wrap) {
        return graphQL(resolver, fetchers, wrap, false)
    }

    /**
     * A GraphQL whose fields are secured for the ADMIN role, and the subscribed field too if
     * {@code subscription} is set.
     */
    private static GraphQL graphQL(GraphQLRolesResolver resolver, Map<String, Map<String, DataFetcher<?>>> fetchers,
                                   Closure<DataFetcher<?>> wrap, boolean subscription) {
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()
        fetchers.each { type, fields ->
            TypeRuntimeWiring.Builder typeWiring = TypeRuntimeWiring.newTypeWiring(type)
            fields.each { name, fetcher ->
                DataFetcher<?> secured = type == "Subscription" && !subscription ? fetcher : new SecuredDataFetcher(ADMIN, resolver, fetcher)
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
