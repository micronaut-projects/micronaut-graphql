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

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.ExceptionWhileDataFetching
import graphql.GraphQLContext
import graphql.GraphQLError
import graphql.GraphqlErrorBuilder
import graphql.execution.DataFetcherResult
import org.reactivestreams.Publisher
import graphql.incremental.DeferPayload
import graphql.incremental.DelayedIncrementalPartialResult
import graphql.incremental.DelayedIncrementalPartialResultImpl
import graphql.incremental.IncrementalExecutionResult
import graphql.incremental.IncrementalExecutionResultImpl
import graphql.incremental.IncrementalPayload
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import graphql.schema.Coercing
import graphql.schema.GraphQLScalarType
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import groovy.transform.CompileStatic
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A schema with a slow field, a field that fails, and a field fetched with a data loader, for the
 * specs of incremental delivery.
 */
@Factory
@Requires(property = "spec.incremental", value = "true")
class IncrementalDeliveryFactory {

    static final String SDL = """
        type Query { hello: String book(id: ID!): Book books: [Book!]! }
        type Mutation { touch: Boolean }
        type Subscription { ticks: Int }
        type Book { id: ID! title: String! slow: String failing: String author: Author opaque: Opaque delayed(ms: Int!): String }
        scalar Opaque
        type Author { name: String! }
    """

    @Prototype
    @Bean(preDestroy = "close")
    IncrementalRegistry registry(IncrementalState state) {
        def registry = new IncrementalRegistry()
        registry.register("authors", DataLoaderFactory.newDataLoader({ List<String> ids ->
            state.batches.add(new ArrayList<>(ids))
            CompletableFuture.completedFuture(ids.collect { [name: "Author " + it] })
        } as BatchLoader<String, Map>))
        state.registries.add(registry)
        registry
    }

    @Singleton
    @Bean
    GraphQL graphQL(IncrementalState state) {
        def books = ["1", "2"].collect { [id: it, title: "Title " + it, authorId: "a" + it] }
        def wiring = RuntimeWiring.newRuntimeWiring()
                .scalar(GraphQLScalarType.newScalar().name("Opaque").coercing(new UnwritableCoercing()).build())
                .type(TypeRuntimeWiring.newTypeWiring("Query")
                        .dataFetcher("hello", { "world" } as DataFetcher)
                        .dataFetcher("book", { env -> books.find { it.id == env.getArgument("id") } } as DataFetcher)
                        .dataFetcher("books", { books } as DataFetcher))
                .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                        .dataFetcher("touch", { state.touches.incrementAndGet(); true } as DataFetcher))
                .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                        // events, once the spec gives them, with an error that the exception resolvers map
                        .dataFetcher("ticks", { env ->
                            state.ticks.thenApply { Publisher<Integer> events ->
                                DataFetcherResult.newResult()
                                        .data(events)
                                        .error(new ExceptionWhileDataFetching(env.executionStepInfo.path,
                                                new IllegalStateException("ticking"), env.field.sourceLocation))
                                        .build()
                            }
                        } as DataFetcher))
                .type(TypeRuntimeWiring.newTypeWiring("Book")
                        .dataFetcher("slow", { env ->
                            state.slowCalls.incrementAndGet()
                            CountDownLatch release = state.release
                            CompletableFuture.supplyAsync {
                                release.await(10, TimeUnit.SECONDS)
                                "slow " + env.source.id
                            }
                        } as DataFetcher)
                        .dataFetcher("failing", { throw new IllegalStateException("secret") } as DataFetcher)
                        .dataFetcher("delayed", { env ->
                            int ms = env.getArgument("ms")
                            CompletableFuture.supplyAsync {
                                Thread.sleep(ms)
                                "after " + ms
                            }
                        } as DataFetcher)
                        .dataFetcher("opaque", { "opaque" } as DataFetcher)
                        .dataFetcher("author", { env -> env.getDataLoader("authors").load(env.source.authorId) } as DataFetcher))
                .build()
        GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(SDL), wiring)).build()
    }

    @Singleton
    @Requires(property = "spec.incremental-tracing", value = "true")
    InMemorySpanExporter spans() {
        InMemorySpanExporter.create()
    }

    @Singleton
    @Requires(property = "spec.incremental-tracing", value = "true")
    @CompileStatic
    OpenTelemetry openTelemetry(InMemorySpanExporter spans) {
        OpenTelemetrySdk.builder()
                .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
                .build()
    }

    /**
     * Adds an extension to each result it intercepts.
     */
    @Singleton
    @Requires(property = "spec.incremental-interceptor", value = "true")
    static class ExtensionInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
            chain.proceed(request).thenApply { result -> result.transform { builder -> builder.addExtension("intercepted", true) } }
        }
    }

    /**
     * Replaces each result it intercepts with one of its own, dropping any incremental payloads.
     */
    @Singleton
    @Requires(property = "spec.incremental-replacing", value = "true")
    static class ReplacingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
            chain.proceed(request).thenApply { result -> ExecutionResult.newExecutionResult().data([replaced: true]).build() }
        }
    }

    /**
     * Replaces each subscription result it intercepts with a plain result of its first event,
     * having subscribed to the events and cancelled them after it.
     */
    @Singleton
    @Requires(property = "spec.incremental-taking-first", value = "true")
    static class TakingFirstInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
            chain.proceed(request).thenCompose { result ->
                Mono.from((Publisher<ExecutionResult>) result.data).toFuture().thenApply { ExecutionResult first ->
                    ExecutionResult.newExecutionResult().data([first: first.data]).build()
                }
            }
        }
    }

    /**
     * Replaces each result it intercepts with an incremental result that has no payloads.
     */
    @Singleton
    @Requires(property = "spec.incremental-replacing-empty", value = "true")
    static class EmptyIncrementalInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
            chain.proceed(request).thenApply { result ->
                (ExecutionResult) IncrementalExecutionResultImpl.newIncrementalExecutionResult().data([replaced: true]).build()
            }
        }
    }

    /**
     * Replaces the payloads of each result it intercepts with payloads of its own, which never
     * subscribe to those of the execution.
     */
    @Singleton
    @Requires(property = "spec.incremental-replacing-independent", value = "true")
    static class IndependentPayloadsInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
            chain.proceed(request).thenApply { result ->
                (ExecutionResult) IncrementalExecutionResultImpl.fromIncrementalExecutionResult((IncrementalExecutionResult) result)
                        .incrementalItemPublisher(Flux.empty())
                        .build()
            }
        }
    }

    /**
     * Changes the last payload of each result it intercepts, as the property says: to one without
     * errors, or to one that tells the same errors in other words.
     */
    @Singleton
    @Requires(property = "spec.incremental-last-payload")
    static class LastPayloadInterceptor implements GraphQLInterceptor {
        private final boolean fallback

        LastPayloadInterceptor(@Property(name = "spec.incremental-last-payload") String change) {
            fallback = change == "fallback"
        }

        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
            chain.proceed(request).thenApply { result ->
                def incremental = (IncrementalExecutionResult) result
                (ExecutionResult) IncrementalExecutionResultImpl.fromIncrementalExecutionResult(incremental)
                        .incrementalItemPublisher(Flux.from(incremental.incrementalItemPublisher)
                                .map { DelayedIncrementalPartialResult payload -> payload.hasNext() ? payload : change(payload) })
                        .build()
            }
        }

        private DelayedIncrementalPartialResult change(DelayedIncrementalPartialResult last) {
            DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                    .incrementalItems(last.incremental.collect { IncrementalPayload item -> change(item) })
                    .hasNext(false)
                    .build()
        }

        private IncrementalPayload change(IncrementalPayload item) {
            DeferPayload.Builder changed = DeferPayload.newDeferredItem().path(item.path).label(item.label)
            if (fallback) {
                return changed.data([slow: "fallback"]).build()
            }
            List<GraphQLError> errors = item.errors.collect { GraphQLError error ->
                GraphqlErrorBuilder.newError().message("Try again").errorType(error.errorType).path(error.path).build()
            }
            changed.errors(errors).build()
        }
    }

    /**
     * Races the execution against a fallback, which wins: the request completes before the
     * execution gives its result.
     */
    @Singleton
    @Requires(property = "spec.incremental-racing", value = "true")
    static class RacingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
            chain.proceed(request)
            CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([fallback: true]).build())
        }
    }

    /**
     * Cancels the result of the request in progress as it maps the errors of its execution, the
     * moment the execution has finished.
     */
    @Singleton
    @Requires(property = "spec.incremental-cancelling", value = "true")
    static class CancellingResolver implements GraphQLExceptionResolver {
        private final IncrementalState state

        CancellingResolver(IncrementalState state) {
            this.state = state
        }

        @Override
        graphql.GraphQLError resolve(Throwable exception, graphql.GraphQLError error) {
            state.stage?.cancel(false)
            null
        }
    }

    /**
     * Takes until the spec releases it to resolve an error, whether or not it is interrupted.
     */
    @Singleton
    @Requires(property = "spec.incremental-slow-resolver", value = "true")
    static class SlowResolver implements GraphQLExceptionResolver {
        private final IncrementalState state

        SlowResolver(IncrementalState state) {
            this.state = state
        }

        @Override
        graphql.GraphQLError resolve(Throwable exception, graphql.GraphQLError error) {
            state.resolving.countDown()
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (state.release.count > 0 && System.nanoTime() < end) {
                try {
                    state.release.await(10, TimeUnit.MILLISECONDS)
                } catch (InterruptedException ignored) {
                    // as a call that cannot be interrupted
                }
            }
            null
        }
    }

    /**
     * Cancels the request once its execution finishes, and then gives the result, in a stage that
     * cannot be cancelled.
     */
    @Singleton
    @Requires(property = "spec.incremental-late", value = "true")
    static class LateInterceptor implements GraphQLInterceptor {
        private final IncrementalState state

        LateInterceptor(IncrementalState state) {
            this.state = state
        }

        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
            CompletableFuture<ExecutionResult> given = new CompletableFuture<>()
            chain.proceed(request).thenAccept { result ->
                state.stage.cancel(false)
                given.complete(result)
                state.lateResults.incrementAndGet()
            }
            given.minimalCompletionStage()
        }
    }

    @Singleton
    @Requires(property = "spec.incremental-metrics", value = "true")
    SimpleMeterRegistry meterRegistry() {
        new SimpleMeterRegistry()
    }

    /**
     * A scalar whose values the JSON serializer cannot write.
     */
    static class UnwritableCoercing implements Coercing<Object, Object> {
        @Override
        Object serialize(Object dataFetcherResult, GraphQLContext graphQLContext, Locale locale) {
            new Unwritable()
        }
    }

    /**
     * A value whose only property fails to be read.
     */
    static class Unwritable {
        String getValue() {
            throw new IllegalStateException("cannot be written")
        }
    }

    static class IncrementalRegistry extends DataLoaderRegistry {
        volatile boolean closed

        void close() {
            closed = true
        }
    }

    @Singleton
    @Requires(property = "spec.incremental", value = "true")
    static class IncrementalState {
        final List<IncrementalRegistry> registries = new CopyOnWriteArrayList<>()
        final List<List<String>> batches = new CopyOnWriteArrayList<>()
        final List<ExecutionInput> inputs = new CopyOnWriteArrayList<>()
        final java.util.concurrent.atomic.AtomicInteger slowCalls = new java.util.concurrent.atomic.AtomicInteger()
        final java.util.concurrent.atomic.AtomicInteger touches = new java.util.concurrent.atomic.AtomicInteger()
        /**
         * What the slow field waits for: nothing, unless a spec holds it.
         */
        volatile CountDownLatch release = new CountDownLatch(0)
        final CountDownLatch resolving = new CountDownLatch(1)
        /**
         * The events of the subscription, once a spec gives them.
         */
        final CompletableFuture<Publisher<Integer>> ticks = new CompletableFuture<>()
        /**
         * The result of the request in progress, which a spec sets.
         */
        volatile CompletableFuture<ExecutionResult> stage
        volatile boolean ticksCancelled
        /**
         * The results that an interceptor gave after the request was cancelled.
         */
        final java.util.concurrent.atomic.AtomicInteger lateResults = new java.util.concurrent.atomic.AtomicInteger()
    }

    /**
     * Records the input of each execution, to check that it is cancelled.
     */
    @Singleton
    @Requires(property = "spec.incremental", value = "true")
    static class InputRecorder implements Instrumentation {
        private final IncrementalState state

        InputRecorder(IncrementalState state) {
            this.state = state
        }

        @Override
        InstrumentationState createState(InstrumentationCreateStateParameters parameters) {
            state.inputs.add(parameters.executionInput)
            null
        }
    }
}
