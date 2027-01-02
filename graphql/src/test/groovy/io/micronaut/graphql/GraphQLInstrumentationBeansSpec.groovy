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
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationContext
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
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
import io.micronaut.context.annotation.Value
import io.micronaut.core.order.Ordered
import jakarta.inject.Named
import jakarta.inject.Singleton
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.dataloader.instrumentation.DataLoaderInstrumentation
import org.dataloader.registries.ScheduledDataLoaderRegistry
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger

class GraphQLInstrumentationBeansSpec extends Specification {

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": "GraphQLInstrumentationBeansSpec"])

    void "an instrumentation bean that the GraphQL bean is built with runs once per operation"() {
        given:
        def counting = context.getBean(CountingInstrumentation)

        when:
        execute("{ hello }")

        then:
        counting.executions.get() == 1
    }

    void "an instrumentation that two chain beans share runs once per operation"() {
        given:
        def shared = context.getBean(SharedInstrumentation)

        when:
        execute("{ hello }")

        then:
        shared.executions.get() == 1
    }

    void "an instrumentation bean that a chain bean has runs once per operation, with the chain"() {
        given:
        def delegate = context.getBean(DelegateInstrumentation)

        when:
        execute("{ hello }")

        then:
        delegate.executions.get() == 1
    }

    void "a registry bean is used as it is, and keeps how it dispatches, with data loader instrumentation beans"() {
        given:
        def factory = context.getBean(SchemaFactory)

        when:
        ExecutionResult result = execute("{ loaded }")

        then:
        result.errors.isEmpty()
        result.data == [loaded: "value of key"]
        factory.seen.get() instanceof ScheduledDataLoaderRegistry
        factory.predicateCalls.get() > 0
    }

    void "an instrumentation bean that a subclass of the chain calls runs once per operation: delegate order #delegateOrder, chain order #chainOrder, built with it #builtWith"() {
        given:
        def subclassContext = ApplicationContext.run(["spec.name": "ChainSubclass", "spec.delegate-order": delegateOrder,
                                                       "spec.chain-order": chainOrder, "spec.built-with-delegate": builtWith])
        def delegate = subclassContext.getBean(SubclassDelegate)
        def chain = subclassContext.getBean(LoggingChain)

        when:
        ExecutionResult result = subclassContext.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ hello }").build())
                .toCompletableFuture().join()

        then: "the subclass is kept, and calls its delegate, which is not added beside it"
        result.errors.isEmpty()
        chain.executions.get() == 1
        delegate.executions.get() == 1

        cleanup:
        subclassContext.close()

        where:
        delegateOrder | chainOrder | builtWith
        1             | 2          | false
        2             | 1          | false
        1             | 2          | true
        2             | 1          | true
    }

    private ExecutionResult execute(String query) {
        context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).build()).toCompletableFuture().join()
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLInstrumentationBeansSpec")
    static class CountingInstrumentation extends SimplePerformantInstrumentation {
        final AtomicInteger executions = new AtomicInteger()

        @Override
        InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters, InstrumentationState state) {
            executions.incrementAndGet()
            return null
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLInstrumentationBeansSpec")
    static class DelegateInstrumentation extends CountingInstrumentation {
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLInstrumentationBeansSpec")
    static class ChainFactory {

        // not a bean of its own: only in the two chains
        final SharedInstrumentation shared = new SharedInstrumentation()

        @Singleton
        @Named("first")
        ChainedInstrumentation chain(DelegateInstrumentation delegate) {
            return new ChainedInstrumentation([delegate, shared] as List<Instrumentation>)
        }

        @Singleton
        @Named("second")
        ChainedInstrumentation secondChain() {
            return new ChainedInstrumentation([shared] as List<Instrumentation>)
        }

        @Singleton
        SharedInstrumentation shared() {
            return shared
        }
    }

    static class SubclassDelegate extends SimplePerformantInstrumentation implements Ordered {
        final AtomicInteger executions = new AtomicInteger()
        final int order

        SubclassDelegate(int order) {
            this.order = order
        }

        @Override
        int getOrder() {
            return order
        }

        @Override
        InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters, InstrumentationState state) {
            executions.incrementAndGet()
            return null
        }
    }

    // a chain that does something of its own, so that it is kept as it is
    static class LoggingChain extends ChainedInstrumentation implements Ordered {
        final AtomicInteger executions = new AtomicInteger()
        final int order

        LoggingChain(List<Instrumentation> instrumentations, int order) {
            super(instrumentations)
            this.order = order
        }

        @Override
        int getOrder() {
            return order
        }

        @Override
        InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters, InstrumentationState state) {
            executions.incrementAndGet()
            return super.beginExecution(parameters, state)
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "ChainSubclass")
    static class SubclassFactory {

        @Singleton
        SubclassDelegate delegate(@Value('${spec.delegate-order}') int order) {
            return new SubclassDelegate(order)
        }

        @Singleton
        LoggingChain chain(SubclassDelegate delegate, @Value('${spec.chain-order}') int order) {
            return new LoggingChain([delegate] as List<Instrumentation>, order)
        }

        @Bean
        @Singleton
        GraphQL graphQL(SubclassDelegate delegate, @Value('${spec.built-with-delegate}') boolean builtWithDelegate) {
            def registry = new SchemaParser().parse("type Query { hello: String }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("hello", { "world" } as DataFetcher))
                    .build()
            def builder = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring))
            if (builtWithDelegate) {
                builder.instrumentation(delegate)
            }
            return builder.build()
        }
    }

    static class SharedInstrumentation extends SimplePerformantInstrumentation {
        final AtomicInteger executions = new AtomicInteger()

        @Override
        InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters, InstrumentationState state) {
            executions.incrementAndGet()
            return null
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLInstrumentationBeansSpec")
    static class NoopDataLoaderInstrumentation implements DataLoaderInstrumentation {
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLInstrumentationBeansSpec")
    static class SchemaFactory {

        final AtomicInteger predicateCalls = new AtomicInteger()
        final java.util.concurrent.atomic.AtomicReference<DataLoaderRegistry> seen = new java.util.concurrent.atomic.AtomicReference<>()

        // a registry for each request, as the executor asks for one for each
        @Prototype
        DataLoaderRegistry registry() {
            def loader = DataLoaderFactory.newDataLoader({ List<String> keys ->
                CompletableFuture.completedFuture(keys.collect { "value of " + it })
            } as BatchLoader<String, String>)
            ScheduledDataLoaderRegistry.newScheduledRegistry()
                    .register("values", loader)
                    .dispatchPredicate { key, dataLoader -> predicateCalls.incrementAndGet(); true }
                    .build()
        }

        @Bean
        @Singleton
        GraphQL graphQL(CountingInstrumentation counting) {
            def registry = new SchemaParser().parse("type Query { hello: String, loaded: String }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            .dataFetcher("loaded", { env ->
                                seen.set(env.dataLoaderRegistry)
                                env.getDataLoader("values").load("key")
                            } as DataFetcher))
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring))
                    .instrumentation(counting)
                    .build()
        }
    }
}
