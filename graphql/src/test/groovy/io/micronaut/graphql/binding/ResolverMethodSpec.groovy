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

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.FieldCoordinates
import graphql.schema.GraphQLObjectType
import graphql.schema.GraphQLSchema
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import groovy.transform.CompileStatic
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.annotation.NonBlocking
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.ThreadPropagatedContextElement
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Subscription
import io.micronaut.scheduling.annotation.ExecuteOn
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
import org.reactivestreams.FlowAdapters
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit

class ResolverMethodSpec extends Specification {

    static final String SPEC = "ResolverMethodSpec"

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "the result of a resolver is adapted to the value of its field: #field"() {
        when:
        ExecutionResult result = execute("{ $field }")

        then:
        result.errors.isEmpty()
        result.getData() == [(field): expected]

        where:
        field            | expected
        "optional"       | "a"
        "emptyOptional"  | null
        "optionalInt"    | 1
        "emptyInt"       | null
        "optionalLong"   | 2
        "emptyLong"      | null
        "optionalDouble" | 3.5d
        "emptyDouble"    | null
        "mono"           | "a"
        "emptyMono"      | null
        "monoOfList"     | ["a", "b"]
        "publisher"      | ["a", "b"]
        "flow"           | ["a", "b"]
        // a field that is not a list takes the first value of a stream
        "firstOfFlow"    | "a"
        "offloadedStage" | "a"
        "offloadedMono"  | "a"
        "nothing"        | null
    }

    void "the failure of what a resolver gives later is that of its field: #field"() {
        when:
        ((CompletableFuture<?>) fetch("Query", field)).join()

        then:
        def e = thrown(CompletionException)
        e.cause instanceof IllegalStateException
        e.cause.message == field

        where:
        field << ["failedMono", "failedPublisher", "offloadedFailedStage", "offloadedFailure"]
    }

    void "an Error on the thread of the operation fails its field, and not the operation: #field"() {
        when:
        ExecutionResult result = execute("{ optional $field }")

        then:
        result.getData() == [optional: "a", (name): null]
        result.errors*.path == [[name]]
        result.errors[0].message == "Internal server error"

        where:
        field                               | name
        "nonBlockingError"                  | "nonBlockingError"
        "stageError"                        | "stageError"
        'argumentError(input: { a: "b" })'  | "argumentError"
    }

    void "a subscription method that throws an Error fails the subscription field"() {
        when:
        ExecutionResult result = execute("subscription { errorEvents }")

        then:
        result.errors*.path == [["errorEvents"]]
        result.errors[0].message == "Internal server error"
    }

    void "cancelling the result of an offloaded resolver cancels the stage it gave"() {
        given:
        Api api = context.getBean(Api)

        when:
        CompletableFuture<?> result = (CompletableFuture<?>) fetch("Query", "offloadedPending")

        then:
        api.called.await(5, TimeUnit.SECONDS)

        when:
        // the stage is linked to the result once the method has returned it
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (api.pending.numberOfDependents == 0 && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        result.cancel(false)

        then:
        api.pending.cancelled
    }

    void "an offloaded resolver fails when the context of the operation cannot be restored on its thread"() {
        given:
        Thread caller = Thread.currentThread()
        def element = new ThreadPropagatedContextElement<String>() {
            @Override
            String updateThreadContext() {
                if (Thread.currentThread() != caller) {
                    throw new IllegalStateException("no context")
                }
                return null
            }

            @Override
            void restoreThreadContext(String oldState) {
            }
        }

        and: "an executor that does not propagate the context itself, as those of Micronaut do"
        def executor = { Runnable task -> Thread.startVirtualThread(task) } as Executor
        def method = new ResolverMethod(context.getBeanDefinition(Api).findMethod("offloadedStage").get(), { context.getBean(Api) }, executor)

        when:
        invoke(method, PropagatedContext.empty().plus(element)).get(1, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause.message == "no context"
    }

    void "a subscription gives the events of a #field"() {
        when:
        ExecutionResult result = execute("subscription { $field }")

        then:
        result.errors.isEmpty()
        Flux.from((Publisher<ExecutionResult>) result.getData()).collectList().block()*.getData() == [[(field): 1], [(field): 2]]

        where:
        field << ["publisherEvents", "flowEvents"]
    }

    void "a subscription method that gives no publisher fails, and names what it gave"() {
        when:
        fetch("Subscription", "notEvents")

        then:
        def e = thrown(IllegalStateException)
        e.message == "A subscription method must return a Publisher, not java.lang.Integer"
    }

    void "a subscription method may give null"() {
        expect:
        fetch("Subscription", "noEvents") == null
    }

    private ExecutionResult execute(String query) {
        return context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).build()).toCompletableFuture().join()
    }

    @CompileStatic // which calls the package-private method
    private static CompletableFuture<?> invoke(ResolverMethod method, PropagatedContext propagatedContext) {
        return (CompletableFuture<?>) method.invoke(new Object[0], ResolverMethod.ResultAdapter.FIELD_SINGLE, propagatedContext)
    }

    private Object fetch(String typeName, String field) {
        GraphQLSchema schema = context.getBean(GraphQL).graphQLSchema
        def definition = ((GraphQLObjectType) schema.getType(typeName)).getFieldDefinition(field)
        def fetcher = schema.codeRegistry.getDataFetcher(FieldCoordinates.coordinates(typeName, field), definition)
        return fetcher.get(DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
                .graphQLContext(GraphQLContext.newContext().build())
                .fieldDefinition(definition)
                .fieldType(definition.type)
                .build())
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query {
                    optional: String, emptyOptional: String
                    optionalInt: Int, emptyInt: Int, optionalLong: Int, emptyLong: Int, optionalDouble: Float, emptyDouble: Float
                    mono: String, emptyMono: String, monoOfList: [String], publisher: [String], flow: [String], firstOfFlow: String
                    offloadedStage: String, offloadedMono: String, nothing: String
                    failedMono: String, failedPublisher: [String], offloadedFailedStage: String, offloadedFailure: String
                    offloadedPending: String
                    nonBlockingError: String, stageError: String, argumentError(input: Refusing): String
                }
                input Refusing { a: String }
                type Subscription { publisherEvents: Int, flowEvents: Int, notEvents: Int, noEvents: Int, errorEvents: Int }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {

        final CountDownLatch called = new CountDownLatch(1)
        final CompletableFuture<String> pending = new CompletableFuture<>()

        @Query
        Optional<String> optional() {
            return Optional.of("a")
        }

        @Query
        Optional<String> emptyOptional() {
            return Optional.empty()
        }

        @Query
        OptionalInt optionalInt() {
            return OptionalInt.of(1)
        }

        @Query
        OptionalInt emptyInt() {
            return OptionalInt.empty()
        }

        @Query
        OptionalLong optionalLong() {
            return OptionalLong.of(2)
        }

        @Query
        OptionalLong emptyLong() {
            return OptionalLong.empty()
        }

        @Query
        OptionalDouble optionalDouble() {
            return OptionalDouble.of(3.5d)
        }

        @Query
        OptionalDouble emptyDouble() {
            return OptionalDouble.empty()
        }

        @Query
        Mono<String> mono() {
            return Mono.just("a")
        }

        @Query
        Mono<String> emptyMono() {
            return Mono.empty()
        }

        @Query
        Mono<List<String>> monoOfList() {
            return Mono.just(["a", "b"])
        }

        @Query
        Publisher<String> publisher() {
            return Flux.just("a", "b")
        }

        @Query
        Flow.Publisher<String> flow() {
            return FlowAdapters.toFlowPublisher(Flux.just("a", "b"))
        }

        @Query
        Flow.Publisher<String> firstOfFlow() {
            return FlowAdapters.toFlowPublisher(Flux.just("a", "b"))
        }

        @Query
        @ExecuteOn("io")
        CompletableFuture<String> offloadedStage() {
            return CompletableFuture.completedFuture("a")
        }

        @Query
        @ExecuteOn("io")
        Mono<String> offloadedMono() {
            return Mono.just("a")
        }

        @Query
        @Nullable String nothing() {
            return null
        }

        @Query
        Mono<String> failedMono() {
            return Mono.error(new IllegalStateException("failedMono"))
        }

        @Query
        Flux<String> failedPublisher() {
            return Flux.just("a").concatWith(Flux.error(new IllegalStateException("failedPublisher")))
        }

        @Query
        @ExecuteOn("io")
        CompletableFuture<String> offloadedFailedStage() {
            return CompletableFuture.failedFuture(new IllegalStateException("offloadedFailedStage"))
        }

        @Query
        @ExecuteOn("io")
        String offloadedFailure() {
            throw new IllegalStateException("offloadedFailure")
        }

        @Query
        @ExecuteOn("io")
        CompletableFuture<String> offloadedPending() {
            called.countDown()
            return pending
        }

        @Query
        @NonBlocking
        String nonBlockingError() {
            throw new AssertionError("nonBlockingError")
        }

        @Query
        CompletableFuture<String> stageError() {
            throw new NoClassDefFoundError("example/Missing")
        }

        @Query
        String argumentError(Refusing input) {
            return input.a
        }

        @Subscription
        Publisher<Integer> errorEvents() {
            throw new NoClassDefFoundError("example/Missing")
        }

        @Subscription
        Publisher<Integer> publisherEvents() {
            return Flux.just(1, 2)
        }

        @Subscription
        Flow.Publisher<Integer> flowEvents() {
            return FlowAdapters.toFlowPublisher(Flux.just(1, 2))
        }

        @Subscription
        Object notEvents() {
            return 1
        }

        @Subscription
        @Nullable Publisher<Integer> noEvents() {
            return null
        }
    }

    @Introspected
    static class Refusing {
        private String a

        String getA() {
            return a
        }

        void setA(String a) {
            throw new AssertionError("a")
        }
    }
}
