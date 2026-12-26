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
import groovy.transform.CompileStatic
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.core.propagation.ThreadPropagatedContextElement
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.binding.RuntimeWiringConfigurer
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.context.Scope
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.dataloader.BatchLoaderEnvironment
import org.dataloader.BatchLoader
import org.dataloader.BatchLoaderWithContext
import org.dataloader.BatchPublisher
import org.dataloader.BatchPublisherWithContext
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderOptions
import org.dataloader.DataLoaderRegistry
import org.dataloader.DelegatingDataLoader
import org.dataloader.MappedBatchLoader
import org.dataloader.MappedBatchLoaderWithContext
import org.dataloader.MappedBatchPublisher
import org.dataloader.MappedBatchPublisherWithContext
import org.dataloader.instrumentation.DataLoaderInstrumentation
import org.dataloader.instrumentation.DataLoaderInstrumentationContext
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.BlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

class RegistrarDataLoaderContextSpec extends Specification {

    static final String SPEC = "RegistrarDataLoaderContextSpec"
    static final String TRACED = "spec.traced"

    static final List<String> KINDS = ["list", "listWithContext", "mapped", "mappedWithContext",
                                       "publisher", "publisherWithContext", "mappedPublisher", "mappedPublisherWithContext"]

    static final List<String> OTHERS = ["primed", "preloaded", "held", "delegating", "traced",
                                        "registeredPrimed", "registeredHeld", "instrumentedDelegating"]

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    // of its own, since with an instrumentation the registry registers copies of the loaders
    @Shared
    @AutoCleanup
    ApplicationContext tracedContext = ApplicationContext.run(["spec.name": SPEC, (TRACED): true])

    void "each kind of batch function of a registrar runs in the context of the request with #mode dispatching"() {
        given:
        Schema schema = context.getBean(Schema)
        Registrar registrar = context.getBean(Registrar)

        when: "the level is completed by a thread outside the request, once execute has returned"
        CompletableFuture<ExecutionResult> pending = execute("{ item { ${KINDS.join(' ')} primed } }", mode)
        schema.complete()
        ExecutionResult result = pending.get(10, TimeUnit.SECONDS)

        then:
        result.errors.isEmpty()
        result.<Map<String, Map<String, String>>> getData().item == KINDS.collectEntries { [(it): "alice"] } + [primed: "primed"]
        registrar.threads.toSet() == ["completer"] as Set

        where:
        mode << ["level", "chaining", "exhausted"]
    }

    void "a key that a registrar loaded, or loads with a loader it kept, is dispatched"() {
        when:
        CompletableFuture<ExecutionResult> pending = execute("{ item { preloaded held } }")
        context.getBean(Schema).complete()
        ExecutionResult result = pending.get(10, TimeUnit.SECONDS)

        then:
        result.errors.isEmpty()
        result.<Map<String, Map<String, String>>> getData().item == [preloaded: "alice", held: "alice"]
    }

    void "a delegating data loader of a registrar keeps what it overrides"() {
        when:
        CompletableFuture<ExecutionResult> pending = execute("{ item { delegating } }")
        context.getBean(Schema).complete()
        ExecutionResult result = pending.get(10, TimeUnit.SECONDS)

        then:
        result.errors.isEmpty()
        result.<Map<String, Map<String, String>>> getData().item == [delegating: "own key"]
    }

    void "a batch function of a registrar sees the span of its batch, in the context of the operation"() {
        given: "a request with a span of its own on the propagated context, which that of the batch is to hide"
        InMemorySpanExporter spans = tracedContext.getBean(InMemorySpanExporter)
        Span request = tracedContext.getBean(OpenTelemetry).getTracer("test").spanBuilder("request").startSpan()

        when: "the batch is dispatched by a thread outside the request"
        CompletableFuture<ExecutionResult> pending = PropagatedContext.getOrEmpty().plus(new RequestSpan(request))
                .propagate({ execute("{ item { traced } }", "level", tracedContext) } as Supplier)
        boolean contextLeft = tracedContext.getBean(Schema).complete().get(10, TimeUnit.SECONDS)
        ExecutionResult result = pending.get(10, TimeUnit.SECONDS)
        SpanData batch = spans.finishedSpanItems.find { it.name == "dataloader traced" }
        SpanData operation = spans.finishedSpanItems.find { it.traceId == batch.traceId && it.name == "query" }

        then: "it sees the user of the request, the element of the other instrumentation and its own span"
        result.errors.isEmpty()
        result.<Map<String, Map<String, String>>> getData().item == [traced: "alice acme " + batch.spanId]

        and: "the span of the batch is a child of that of the operation"
        batch.parentSpanId == operation.spanId
        operation.parentSpanId == request.spanContext.spanId

        and: "the thread that dispatched the batch has its own context again"
        !contextLeft

        cleanup:
        request?.end()
    }

    void "a registrar can prime, keep and delegate to a loader, #description"() {
        when:
        CompletableFuture<ExecutionResult> pending = execute(
                "{ item { registeredPrimed registeredHeld instrumentedDelegating } }", "level", application)
        application.getBean(Schema).complete()
        ExecutionResult result = pending.get(10, TimeUnit.SECONDS)

        then:
        result.errors.isEmpty()
        result.<Map<String, Map<String, String>>> getData().item ==
                [registeredPrimed: "primed", registeredHeld: "alice", instrumentedDelegating: "own key"]

        where:
        description                  | application
        "without an instrumentation" | context
        "with instrumentations"      | tracedContext
    }

    private CompletableFuture<ExecutionResult> execute(String query, String mode = "level",
                                                       ApplicationContext application = context) {
        GraphQLRequest request = GraphQLRequest.builder(query).build()
        if (mode != "level") {
            request.configureExecutionInput { input ->
                def config = GraphQL.unusualConfiguration(input).dataloaderConfig()
                if (mode == "chaining") {
                    config.enableDataLoaderChaining(true)
                } else {
                    config.enableDataLoaderExhaustedDispatching(true)
                }
            }
        }
        PropagatedContext.getOrEmpty().plus(new User("alice"))
                .propagate({ application.getBean(GraphQLExecutor).execute(request) } as Supplier)
                .toCompletableFuture()
    }

    static class User implements PropagatedContextElement {
        final String name

        User(String name) {
            this.name = name
        }
    }

    static class Tenant implements PropagatedContextElement {
        final String name

        Tenant(String name) {
            this.name = name
        }
    }

    /**
     * Makes the span of a request current wherever its context is, as Micronaut Tracing does.
     */
    static class RequestSpan implements ThreadPropagatedContextElement<Scope> {
        private final Span span

        RequestSpan(Span span) {
            this.span = span
        }

        @Override
        Scope updateThreadContext() {
            return span.makeCurrent()
        }

        @Override
        void restoreThreadContext(Scope scope) {
            scope.close()
        }
    }

    static String who() {
        return PropagatedContext.getOrEmpty().find(User).map { it.name }.orElse("nobody")
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Registrar implements DataLoaderRegistrar {

        final List<String> threads = new CopyOnWriteArrayList<>()
        volatile DataLoader<String, String> held
        volatile DataLoader<String, String> registeredHeld

        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            def done = { value -> CompletableFuture.completedFuture(value) }
            def values = { keys ->
                threads.add(Thread.currentThread().name)
                keys.collect { who() }
            }
            // without the thread: a preloaded key is dispatched by the first level, on the thread of the request
            def current = { keys -> keys.collect { who() } }
            def byKey = { keys ->
                threads.add(Thread.currentThread().name)
                keys.collectEntries { [(it): who()] }
            }
            registry.register("list", DataLoaderFactory.newDataLoader({ keys -> done(values(keys)) } as BatchLoader))
            registry.register("listWithContext", DataLoaderFactory.newDataLoader(
                    { keys, env -> done(values(keys)) } as BatchLoaderWithContext))
            registry.register("mapped", DataLoaderFactory.newMappedDataLoader({ keys -> done(byKey(keys)) } as MappedBatchLoader))
            registry.register("mappedWithContext", DataLoaderFactory.newMappedDataLoader(
                    { keys, env -> done(byKey(keys)) } as MappedBatchLoaderWithContext))
            registry.register("publisher", DataLoaderFactory.newPublisherDataLoader(
                    { keys, subscriber -> Flux.fromIterable(values(keys)).subscribe(subscriber) } as BatchPublisher))
            registry.register("publisherWithContext", DataLoaderFactory.newPublisherDataLoader(
                    { keys, subscriber, env -> Flux.fromIterable(values(keys)).subscribe(subscriber) } as BatchPublisherWithContext))
            registry.register("mappedPublisher", DataLoaderFactory.newMappedPublisherDataLoader(
                    { keys, subscriber -> Flux.fromIterable(byKey(keys).entrySet()).subscribe(subscriber) } as MappedBatchPublisher))
            registry.register("mappedPublisherWithContext", DataLoaderFactory.newMappedPublisherDataLoader(
                    { keys, subscriber, env -> Flux.fromIterable(byKey(keys).entrySet()).subscribe(subscriber) } as MappedBatchPublisherWithContext))
            DataLoader<String, String> primed = DataLoaderFactory.newDataLoader("primed",
                    { keys -> done(values(keys)) } as BatchLoader)
            primed.prime("key", "primed")
            registry.register("primed", primed)
            // named, since the registry registers a copy of a loader that has no name
            DataLoader<String, String> preloaded = DataLoaderFactory.newDataLoader("preloaded",
                    { keys -> done(current(keys)) } as BatchLoader)
            preloaded.load("key")
            registry.register("preloaded", preloaded)
            held = DataLoaderFactory.newDataLoader("held", { keys -> done(current(keys)) } as BatchLoader)
            registry.register("held", held)
            registry.register("delegating", new OwnDataLoader(DataLoaderFactory.newDataLoader("delegating",
                    { keys -> done(keys) } as BatchLoader)))
            registry.registerAndGet("registeredPrimed", DataLoaderFactory.newDataLoader(
                    { keys -> done(current(keys)) } as BatchLoader)).prime("key", "primed")
            registeredHeld = registry.registerAndGet("registeredHeld", DataLoaderFactory.newDataLoader(
                    { keys -> done(current(keys)) } as BatchLoader))
            DataLoaderOptions.Builder options = DataLoaderOptions.newOptions()
            if (registry.instrumentation != null) {
                options.setInstrumentation(registry.instrumentation)
            }
            registry.register("instrumentedDelegating", new OwnDataLoader(DataLoaderFactory.newDataLoader("instrumentedDelegating",
                    { keys -> done(keys) } as BatchLoader, options.build())))
            registry.register("traced", DataLoaderFactory.newDataLoader({ keys ->
                String tenant = PropagatedContext.getOrEmpty().find(Tenant).map { it.name }.orElse("none")
                done(keys.collect { who() + " " + tenant + " " + Span.current().spanContext.spanId })
            } as BatchLoader))
        }
    }

    static class OwnDataLoader extends DelegatingDataLoader<String, String> {
        OwnDataLoader(DataLoader<String, String> delegate) {
            super(delegate)
        }

        @Override
        CompletableFuture<String> load(String key, Object keyContext) {
            return super.load("own " + key, keyContext)
        }

        @Override
        CompletableFuture<String> load(String key) {
            return super.load("own " + key)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer, RuntimeWiringConfigurer {

        private final BlockingQueue<CompletableFuture<Object>> items = new LinkedBlockingQueue<>()
        @Inject
        Registrar registrar

        /**
         * @return whether the thread that completed the item, and so dispatched the batches, has a propagated context left
         */
        CompletableFuture<Boolean> complete() {
            CompletableFuture<Object> item = items.poll(10, TimeUnit.SECONDS)
            CompletableFuture<Boolean> contextLeft = new CompletableFuture<>()
            new Thread({
                item.complete([:])
                contextLeft.complete(PropagatedContext.find().isPresent())
            }, "completer").start()
            return contextLeft
        }

        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Item { ${(KINDS + OTHERS).collect { "$it: String" }.join(' ')} }
                type Query { item: Item, unused: String }
            """))
        }

        @Override
        void configure(RuntimeWiring.Builder builder) {
            DataFetcher<CompletableFuture<Object>> item = {
                def pending = new CompletableFuture<Object>()
                items.add(pending)
                pending
            }
            builder.type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("item", item))
            def type = TypeRuntimeWiring.newTypeWiring("Item")
            (KINDS + OTHERS - ["held", "registeredHeld"]).each { kind ->
                type.dataFetcher(kind, { env -> env.getDataLoader(kind).load("key") } as DataFetcher)
            }
            type.dataFetcher("held", { env -> registrar.held.load("key") } as DataFetcher)
            type.dataFetcher("registeredHeld", { env -> registrar.registeredHeld.load("key") } as DataFetcher)
            builder.type(type)
        }
    }

    @Factory
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = TRACED)
    static class Tracing {

        @Singleton
        InMemorySpanExporter spans() {
            return InMemorySpanExporter.create()
        }

        @Singleton
        @CompileStatic
        OpenTelemetry openTelemetry(InMemorySpanExporter spans) {
            SdkTracerProvider tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build()
            return OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build()
        }
    }

    /**
     * Puts an element of its own on the context of each batch.
     */
    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = TRACED)
    static class TenantInstrumentation implements DataLoaderInstrumentation {

        @Override
        DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> loader, List<?> keys,
                                                                   BatchLoaderEnvironment environment) {
            def scope = PropagatedContext.getOrEmpty().plus(new Tenant("acme")).propagate()
            return new DataLoaderInstrumentationContext<List<?>>() {
                @Override
                void onDispatched() {
                    scope.close()
                }
            }
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        String unused() {
            return ""
        }
    }
}
