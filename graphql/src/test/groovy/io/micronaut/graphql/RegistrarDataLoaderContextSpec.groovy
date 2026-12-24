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
import jakarta.inject.Singleton
import org.dataloader.BatchLoader
import org.dataloader.BatchLoaderWithContext
import org.dataloader.BatchPublisher
import org.dataloader.BatchPublisherWithContext
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.dataloader.MappedBatchLoader
import org.dataloader.MappedBatchLoaderWithContext
import org.dataloader.MappedBatchPublisher
import org.dataloader.MappedBatchPublisherWithContext
import org.dataloader.instrumentation.DataLoaderInstrumentation
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.TimeUnit

class RegistrarDataLoaderContextSpec extends Specification {

    static final String SPEC = "RegistrarDataLoaderContextSpec"

    static final List<String> KINDS = ["list", "listWithContext", "mapped", "mappedWithContext",
                                       "publisher", "publisherWithContext", "mappedPublisher", "mappedPublisherWithContext"]

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "each kind of batch function of a registrar runs in the context of the request"() {
        when:
        ExecutionResult result = PropagatedContext.getOrEmpty().plus(new User("alice"))
                .propagate({ context.getBean(GraphQLExecutor).execute(GraphQLRequest
                        .builder("{ item { ${KINDS.join(' ')} primed } }").build()) } as java.util.function.Supplier)
                .toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        result.errors.isEmpty()
        result.<Map<String, Map<String, String>>> getData().item == KINDS.collectEntries { [(it): "alice"] } + [primed: "primed"]
    }

    void "a batch function of a registrar still sees the span of its batch, in the context of the operation"() {
        given:
        InMemorySpanExporter spans = InMemorySpanExporter.create()
        def tracing = new GraphQLDataLoaderTracing(openTelemetry(spans), new GraphQLTracingConfiguration())
        String seen = null
        DataLoaderRegistrar registrar = { registry, request ->
            registry.register("names", DataLoaderFactory.newDataLoader({ keys ->
                seen = who() + " " + Span.current().spanContext.spanId
                CompletableFuture.completedFuture(keys)
            } as BatchLoader))
        }
        def beans = Stub(BeanContext) {
            getBeansOfType(DataLoaderInstrumentation) >> [tracing]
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
        seen == "alice " + spans.finishedSpanItems[0].spanId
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

    static String who() {
        return PropagatedContext.getOrEmpty().find(User).map { it.name }.orElse("nobody")
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Registrar implements DataLoaderRegistrar {

        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            def done = { value -> CompletableFuture.completedFuture(value) }
            def values = { keys -> keys.collect { who() } }
            def byKey = { keys -> keys.collectEntries { [(it): who()] } }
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
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer, RuntimeWiringConfigurer {

        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Item { ${KINDS.collect { "$it: String" }.join(' ')} primed: String }
                type Query { item: Item, unused: String }
            """))
        }

        @Override
        void configure(RuntimeWiring.Builder builder) {
            // completed by another thread, outside the request, which dispatches the level below
            DataFetcher<CompletableFuture<Object>> item = {
                CompletableFuture.supplyAsync({
                    Thread.sleep(50)
                    [:]
                }, ForkJoinPool.commonPool())
            }
            builder.type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("item", item))
            def type = TypeRuntimeWiring.newTypeWiring("Item")
            (KINDS + "primed").each { kind ->
                type.dataFetcher(kind, { env -> env.getDataLoader(kind).load("key") } as DataFetcher)
            }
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
