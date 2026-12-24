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
import groovy.transform.CompileStatic
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.BeanContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.binding.RuntimeWiringConfigurer
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer
import io.micronaut.graphql.tracing.GraphQLDataLoaderTracing
import io.micronaut.graphql.tracing.GraphQLTracingConfiguration
import io.micronaut.graphql.tracing.GraphQLTracingInstrumentation
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.TraceFlags
import io.opentelemetry.api.trace.TraceState
import io.opentelemetry.context.Context
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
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

class RegistrarDataLoaderContextSpec extends Specification {

    static final String SPEC = "RegistrarDataLoaderContextSpec"

    static final List<String> KINDS = ["list", "listWithContext", "mapped", "mappedWithContext",
                                       "publisher", "publisherWithContext", "mappedPublisher", "mappedPublisherWithContext"]

    static final List<String> OTHERS = ["primed", "preloaded", "held", "delegating"]

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "each kind of batch function of a registrar runs in the context of the request"() {
        given:
        Schema schema = context.getBean(Schema)
        Registrar registrar = context.getBean(Registrar)

        when: "the level is completed by a thread outside the request, once execute has returned"
        CompletableFuture<ExecutionResult> pending = execute("{ item { ${KINDS.join(' ')} primed } }")
        schema.complete()
        ExecutionResult result = pending.get(10, TimeUnit.SECONDS)

        then:
        result.errors.isEmpty()
        result.<Map<String, Map<String, String>>> getData().item == KINDS.collectEntries { [(it): "alice"] } + [primed: "primed"]
        registrar.threads.toSet() == ["completer"] as Set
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

    void "a key that is yet to be dispatched is not put in the batch again when the caches are emptied"() {
        given:
        List<List<String>> batches = []
        def loaders = new RegistrarDataLoaders(null)
        loaders.register("values", DataLoaderFactory.newDataLoader({ keys ->
            batches.add(keys)
            CompletableFuture.completedFuture(keys)
        } as BatchLoader))
        loaders.adopt()
        DataLoader<String, String> values = loaders.getDataLoader("values")

        when:
        def first = values.load("a")
        loaders.clearCaches()
        def second = values.load("a")
        loaders.dispatchAll()

        then:
        batches == [["a"]]
        first.join() == "a"
        second.join() == "a"

        when:
        loaders.clearCaches()
        values.load("a")
        loaders.dispatchAll()

        then:
        batches == [["a"], ["a"]]
    }

    private CompletableFuture<ExecutionResult> execute(String query) {
        PropagatedContext.getOrEmpty().plus(new User("alice"))
                .propagate({ context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).build()) } as java.util.function.Supplier)
                .toCompletableFuture()
    }

    void "a batch function of a registrar still sees the span of its batch, in the context of the operation"() {
        given:
        InMemorySpanExporter spans = InMemorySpanExporter.create()
        def tracing = new GraphQLDataLoaderTracing(openTelemetry(spans), new GraphQLTracingConfiguration())
        String seen = null
        DataLoaderRegistrar registrar = { registry, request ->
            registry.register("names", DataLoaderFactory.newDataLoader({ keys ->
                String tenant = PropagatedContext.getOrEmpty().find(Tenant).map { it.name }.orElse("none")
                seen = who() + " " + tenant + " " + Span.current().spanContext.spanId
                CompletableFuture.completedFuture(keys)
            } as BatchLoader))
        }
        and: "an instrumentation that puts an element of its own on the context of the batch"
        def other = new DataLoaderInstrumentation() {
            @Override
            DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> loader, List<?> keys,
                                                                       BatchLoaderEnvironment environment) {
                def scope = PropagatedContext.getOrEmpty().plus(new Tenant("acme")).propagate()
                return new DataLoaderInstrumentationContext<List<?>>() {
                    @Override
                    void onDispatched() {
                        scope.close()
                    }

                    @Override
                    void onCompleted(List<?> result, Throwable t) {
                    }
                }
            }
        }
        def beans = Stub(BeanContext) {
            getBeansOfType(DataLoaderInstrumentation) >> [tracing, other]
        }
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput("{ unused }")
        new OperationDataLoaderSupport(beans, null, [registrar]).configure(builder, GraphQLRequest.builder("{ unused }").build())
        ExecutionInput input = builder.build()
        and: "the context of the operation has a span of its own, which that of the batch is to hide"
        def operationSpan = Context.root().with(Span.wrap(SpanContext.create(
                "0af7651916cd43dd8448eb211c80319c", "b7ad6b7169203331", TraceFlags.sampled, TraceState.default)))
        input.graphQLContext.<RegistrarDataLoaders> get(RegistrarDataLoaders.KEY)
                .start(OperationPropagatedContext.start(PropagatedContext.empty()
                        .plus(new User("alice"))
                        .plus(new GraphQLTracingInstrumentation.ContextElement(operationSpan, operationSpan))))

        when:
        def names = input.dataLoaderRegistry.getDataLoader("names")
        names.load("a")
        names.dispatch().join()

        then:
        seen == "alice acme " + spans.finishedSpanItems[0].spanId
        !PropagatedContext.find().isPresent()
    }

    @CompileStatic
    private static OpenTelemetry openTelemetry(InMemorySpanExporter spans) {
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build()
        return OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build()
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

    static String who() {
        return PropagatedContext.getOrEmpty().find(User).map { it.name }.orElse("nobody")
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Registrar implements DataLoaderRegistrar {

        final List<String> threads = new CopyOnWriteArrayList<>()
        volatile DataLoader<String, String> held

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

        void complete() {
            CompletableFuture<Object> item = items.poll(10, TimeUnit.SECONDS)
            new Thread({ item.complete([:]) }, "completer").start()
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
            (KINDS + OTHERS - "held").each { kind ->
                type.dataFetcher(kind, { env -> env.getDataLoader(kind).load("key") } as DataFetcher)
            }
            type.dataFetcher("held", { env -> registrar.held.load("key") } as DataFetcher)
            builder.type(type)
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
