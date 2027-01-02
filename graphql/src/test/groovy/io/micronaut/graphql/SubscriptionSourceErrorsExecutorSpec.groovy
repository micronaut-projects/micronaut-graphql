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

import graphql.ErrorType
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.DataFetcherExceptionHandler
import graphql.execution.DataFetcherExceptionHandlerParameters
import graphql.execution.DataFetcherExceptionHandlerResult
import graphql.schema.DataFetcher
import graphql.schema.TypeResolver
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.core.propagation.ThreadPropagatedContextElement
import io.micronaut.graphql.annotation.GraphQLError
import jakarta.inject.Singleton
import org.reactivestreams.FlowAdapters
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.publisher.Flux
import reactor.core.publisher.Signal
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

class SubscriptionSourceErrorsExecutorSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": "SubscriptionSourceErrorsExecutorSpec"])

    void "a subscriber of the publisher gets the #field failure as a last result, then completion"() {
        when:
        List<Signal<ExecutionResult>> signals = signals(field)

        then:
        signals*.onNext == [true, false]
        signals.last().onComplete
        !signals[0].get().dataPresent
        signals[0].get().errors*.message == [message]
        signals[0].get().errors[0].path == [field]

        where:
        field       | message
        "handled"   | "Handled"
        "thrown"    | "Handled"
        "deferred"  | "Handled"
        "flow"      | "Handled"
        "assertion" | "Internal server error"
    }

    void "the events whose fields are in progress as the source fails are delivered before its error"() {
        given:
        SchemaFactory.later = (1..3).collect { new CompletableFuture<Object>() }
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("subscription { slow { n later } }").build()).toCompletableFuture().join()

        when: "the source has given its events and failed, before any event is complete"
        CompletableFuture<List<Signal<ExecutionResult>>> signals = Flux.from(result.<Publisher<ExecutionResult>> getData())
                .materialize().collectList().toFuture()

        then:
        !signals.done

        when:
        SchemaFactory.later.eachWithIndex { future, i -> future.complete(i + 1) }

        then:
        def received = signals.get(10, TimeUnit.SECONDS)
        received*.onNext == [true, true, true, true, false]
        received.last().onComplete
        received[0..2]*.get()*.getData() == (1..3).collect { [slow: [n: it, later: it]] }
        !received[3].get().dataPresent
        received[3].get().errors*.message == ["Handled"]
    }

    void "a source fails the stream of an execution that the executor does not run"() {
        when:
        ExecutionResult result = context.getBean(GraphQL).execute("subscription { handled }")
        Signal<ExecutionResult> signal = Flux.from(result.<Publisher<ExecutionResult>> getData()).materialize().blockFirst()

        then: "nothing else would tell of its failure"
        StreamErrors.unwrap(signal.throwable) instanceof IllegalStateException
    }

    void "a fatal error of a source that #how it fails the stream"() {
        when:
        List<Signal<ExecutionResult>> signals = signals(field)

        then:
        signals.size() == 1
        StreamErrors.unwrap(signals[0].throwable) instanceof OutOfMemoryError

        where:
        field        | how
        "fatal"      | "signals"
        "fatalThrow" | "throws"
    }

    void "a failure to execute an event fails the stream, and no handler is asked"() {
        when:
        List<Signal<ExecutionResult>> signals = signals("unresolved { name }")

        then:
        signals.size() == 1
        signals[0].throwable.message == "No type"
    }

    void "the exception handler of the application gets the failure of a future source as it is"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("subscription { failed }").build()).toCompletableFuture().join()

        then:
        result.errors*.message == ["IllegalStateException"]
    }

    void "a source of a future completed in the context of another request runs in that of its own"() {
        given:
        SchemaFactory.pending = new CompletableFuture<>()
        CompletableFuture<ExecutionResult> execution = PropagatedContext.empty().plus(new User("alice")).propagate({
            context.getBean(GraphQLExecutor)
                    .execute(GraphQLRequest.builder("subscription { whose }").build()).toCompletableFuture()
        } as Supplier)

        when:
        PropagatedContext.empty().plus(new User("bob")).propagate({
            SchemaFactory.pending.complete(Flux.defer {
                Flux.just(PropagatedContext.getOrEmpty().find(User).map { it.name }.orElse("nobody"))
            })
        } as Supplier)
        List<ExecutionResult> events = Flux.from(execution.join().<Publisher<ExecutionResult>> getData()).collectList().block()

        then:
        events*.getData() == [[whose: "alice"]]
    }

    void "a source that is a publisher of the JDK and of Reactive Streams gives its events"() {
        when:
        List<Signal<ExecutionResult>> signals = signals("both")

        then:
        signals*.onNext == [true, false]
        signals[0].get().getData() == [both: 1]
    }

    void "an execution ends when the context of the request cannot be restored for the source of a future"() {
        given:
        SchemaFactory.pending = new CompletableFuture<>()
        FailingOnce element = new FailingOnce()
        CompletableFuture<ExecutionResult> execution = PropagatedContext.empty().plus(element).propagate({
            context.getBean(GraphQLExecutor)
                    .execute(GraphQLRequest.builder("subscription { whose }").build()).toCompletableFuture()
        } as Supplier)

        when:
        element.fail = true
        SchemaFactory.pending.complete(Flux.just("alice"))
        ExecutionResult result = execution.get(10, TimeUnit.SECONDS)

        then:
        !element.fail
        result.errors*.message == ["UnsupportedOperationException"]
    }

    private List<Signal<ExecutionResult>> signals(String field) {
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("subscription { $field }").build()).toCompletableFuture().join()
        Flux.from(result.<Publisher<ExecutionResult>> getData()).materialize().collectList().block()
    }

    /**
     * A source that throws as it is asked for elements, instead of signalling.
     */
    static Publisher<Object> throwing(Throwable failure) {
        return { Subscriber<Object> subscriber ->
            subscriber.onSubscribe(new Subscription() {
                @Override
                void request(long n) {
                    throw failure
                }

                @Override
                void cancel() {
                }
            })
        } as Publisher<Object>
    }

    @Factory
    @Requires(property = "spec.name", value = "SubscriptionSourceErrorsExecutorSpec")
    static class SchemaFactory {

        static CompletableFuture<Object> pending
        static List<CompletableFuture<Object>> later

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                type Query { hello: String }
                interface Named { name: String }
                type Thing implements Named { name: String }
                type Slow { n: Int, later: Int }
                type Subscription {
                    handled: Int, thrown: Int, deferred: Int, assertion: Int, fatal: Int, fatalThrow: Int, unresolved: Named,
                    flow: Int, both: Int, failed: Int, whose: String, slow: Slow
                }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Named")
                            .typeResolver({ throw new IllegalStateException("No type") } as TypeResolver))
                    .type(TypeRuntimeWiring.newTypeWiring("Slow")
                            .dataFetcher("later", { SchemaFactory.later[it.source.n - 1] } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("slow", {
                                Flux.range(1, 3).map { [n: it] }.concatWith(Flux.error(new IllegalStateException()))
                            } as DataFetcher)
                            .dataFetcher("handled", { Flux.error(new IllegalStateException()) } as DataFetcher)
                            .dataFetcher("thrown", { throwing(new IllegalStateException()) } as DataFetcher)
                            .dataFetcher("deferred", {
                                CompletableFuture.completedFuture(Flux.error(new IllegalStateException()))
                            } as DataFetcher)
                            .dataFetcher("flow", {
                                FlowAdapters.toFlowPublisher(Flux.error(new IllegalStateException()))
                            } as DataFetcher)
                            .dataFetcher("both", { new BothPublisher() } as DataFetcher)
                            .dataFetcher("failed", {
                                CompletableFuture.failedFuture(new IllegalStateException())
                            } as DataFetcher)
                            .dataFetcher("whose", { SchemaFactory.pending } as DataFetcher)
                            .dataFetcher("assertion", { Flux.error(new AssertionError()) } as DataFetcher)
                            .dataFetcher("fatal", { Flux.error(new OutOfMemoryError()) } as DataFetcher)
                            .dataFetcher("fatalThrow", { throwing(new OutOfMemoryError()) } as DataFetcher)
                            .dataFetcher("unresolved", { Flux.just([name: "x"]) } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring))
                    .defaultDataFetcherExceptionHandler({ DataFetcherExceptionHandlerParameters parameters ->
                        CompletableFuture.completedFuture(DataFetcherExceptionHandlerResult.newResult()
                                .error(graphql.GraphQLError.newError()
                                        .message(parameters.exception.class.simpleName)
                                        .errorType(ErrorType.DataFetchingException)
                                        .build())
                                .build())
                    } as DataFetcherExceptionHandler)
                    .build()
        }
    }

    static class BothPublisher implements Flow.Publisher<Object>, Publisher<Object> {
        @Override
        void subscribe(Flow.Subscriber<? super Object> subscriber) {
            FlowAdapters.toFlowPublisher(Flux.just(1)).subscribe(subscriber)
        }

        @Override
        void subscribe(Subscriber<? super Object> subscriber) {
            Flux.just(1).subscribe(subscriber)
        }
    }

    static class FailingOnce implements ThreadPropagatedContextElement<Object> {
        volatile boolean fail

        @Override
        Object updateThreadContext() {
            if (fail) {
                fail = false
                throw new UnsupportedOperationException()
            }
            return null
        }

        @Override
        void restoreThreadContext(Object oldState) {
        }
    }

    static class User implements PropagatedContextElement {
        final String name

        User(String name) {
            this.name = name
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "SubscriptionSourceErrorsExecutorSpec")
    static class Errors {

        @GraphQLError
        graphql.GraphQLError handled(IllegalStateException exception) {
            return graphql.GraphQLError.newError()
                    .message("Handled")
                    .errorType(ErrorType.DataFetchingException)
                    .build()
        }
    }
}
