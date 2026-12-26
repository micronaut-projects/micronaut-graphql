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
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.BeanProvider
import io.micronaut.context.scope.AbstractConcurrentCustomScope
import io.micronaut.context.scope.CreatedBean
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.graphql.persisted.PersistedDocumentInterceptorSpec.FailingContextElement
import io.micronaut.http.HttpRequest
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.inject.BeanIdentifier
import jakarta.annotation.PreDestroy
import jakarta.inject.Scope
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import org.dataloader.BatchLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.lang.annotation.Documented
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Supplier

class DataLoaderRegistryLifecycleSpec extends Specification {

    @AutoCleanup
    ApplicationContext context

    void "a prototype registry is destroyed when its query ends"() {
        given:
        start("prototype")
        def registries = context.getBean(Registries)

        when:
        ExecutionResult result = execute("{ hello }")

        then:
        result.errors.isEmpty()
        registries.created.size() == 1
        registries.created[0].closed
    }

    void "the prototype beans a prototype registry depends on are destroyed with it"() {
        given:
        start("prototype")
        def registries = context.getBean(Registries)

        when:
        execute("{ hello }")

        then:
        registries.created.size() == 1
        registries.created[0].closed
        registries.dependencies.size() == 1
        registries.dependencies[0].disposed
    }

    void "a prototype registry and the prototype beans it depends on are destroyed when a pending query is cancelled"() {
        given:
        start("prototype")
        def registries = context.getBean(Registries)

        when:
        CompletableFuture<ExecutionResult> result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("{ pending }").build()).toCompletableFuture()

        then:
        registries.created.size() == 1
        !result.done
        !registries.created[0].closed

        when:
        result.cancel(false)

        then:
        result.cancelled
        registries.created[0].closed
        registries.dependencies[0].disposed
    }

    void "a prototype registry is destroyed in the context of its request when another thread ends the operation"() {
        given:
        start("prototype")
        def registries = context.getBean(Registries)

        when:
        CompletableFuture<ExecutionResult> result = ServerRequestContext.with(HttpRequest.GET("/graphql?n=1"), {
            context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ pending }").build()).toCompletableFuture()
        } as Supplier<CompletableFuture<ExecutionResult>>)
        // outside the request, as a thread that times it out is
        result.cancel(false)

        then:
        registries.created[0].closed
        registries.created[0].closedIn == "/graphql?n=1"
    }

    void "a prototype registry is destroyed though the context of its request cannot be restored on the thread that #ends it"() {
        given:
        start("prototype")
        def registries = context.getBean(Registries)
        PropagatedContext failing = PropagatedContext.empty().plus(new FailingContextElement(Thread.currentThread()))

        when:
        CompletableFuture<ExecutionResult> result = failing.propagate({
            context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ pending }").build()).toCompletableFuture()
        } as Supplier<CompletableFuture<ExecutionResult>>)
        Thread.start { ends == "cancels" ? result.cancel(false) : registries.pending.complete("done") }.join(5000)

        then:
        result.completedExceptionally
        registries.created[0].closed

        where:
        ends << ["cancels", "completes"]
    }

    void "a registry that a custom scope holds is not destroyed when a query ends"() {
        given:
        start("custom")
        def registries = context.getBean(Registries)

        when:
        execute("{ hello }")
        execute("{ hello }")

        then:
        registries.created.size() == 1
        !registries.created[0].closed
    }

    void "a registry from a provider of the caller's own is used and not destroyed"() {
        given:
        start("none")
        def registry = new ClosingRegistry()
        // a data loader that only the caller's registry has
        registry.register("greeting", DataLoaderFactory.newDataLoader(
                { List<String> keys -> CompletableFuture.completedFuture(keys.collect { "hello " + it }) } as BatchLoader<String, String>))
        def executor = new DefaultGraphQLExecutor(context, [], [], context.getBean(GraphQLExecutionInputCustomizer),
                { -> registry } as BeanProvider<DataLoaderRegistry>, [], context.getBean(GraphQLExecutionConfiguration))

        when:
        ExecutionResult first = executor.execute(GraphQLRequest.builder("{ greeting }").build()).toCompletableFuture().join()
        ExecutionResult second = executor.execute(GraphQLRequest.builder("{ greeting }").build()).toCompletableFuture().join()

        then:
        first.errors.isEmpty()
        second.errors.isEmpty()
        first.data == [greeting: "hello world"]
        second.data == [greeting: "hello world"]
        !registry.closed
    }

    void "a prototype registry is destroyed when the events of its subscription end"() {
        given:
        start("prototype")
        def registries = context.getBean(Registries)

        when:
        ExecutionResult result = execute("subscription { ticks }")

        then:
        registries.created.size() == 1
        !registries.created[0].closed

        when:
        List<?> events = Flux.from((Publisher<?>) result.data).collectList().block()

        then:
        events.size() == 3
        registries.created[0].closed
    }

    void "a singleton registry is not destroyed"() {
        given:
        start("singleton")
        def registries = context.getBean(Registries)

        when:
        execute("{ hello }")
        execute("{ hello }")

        then:
        registries.created.size() == 1
        !registries.created[0].closed
    }

    private void start(String scope) {
        context = ApplicationContext.run(["spec.name": "DataLoaderRegistryLifecycleSpec", "registry.scope": scope])
    }

    private ExecutionResult execute(String query) {
        context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).build()).toCompletableFuture().join()
    }

    static class ClosingRegistry extends DataLoaderRegistry {
        volatile boolean closed
        volatile String closedIn

        void close() {
            closed = true
            closedIn = ServerRequestContext.currentRequest().map { it.uri.toString() }.orElse("none")
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "DataLoaderRegistryLifecycleSpec")
    static class Registries {
        final List<ClosingRegistry> created = new CopyOnWriteArrayList<>()
        final List<Dependency> dependencies = new CopyOnWriteArrayList<>()
        final CompletableFuture<String> pending = new CompletableFuture<>()
    }

    /**
     * A prototype bean that a registry depends on, with a pre-destroy method.
     */
    @Prototype
    @Requires(property = "spec.name", value = "DataLoaderRegistryLifecycleSpec")
    static class Dependency {
        volatile boolean disposed

        Dependency(Registries registries) {
            registries.dependencies.add(this)
        }

        @PreDestroy
        void dispose() {
            disposed = true
        }
    }

    /**
     * A scope that holds its beans until the context closes, and is not a scoped proxy.
     */
    @Scope
    @Documented
    @Retention(RetentionPolicy.RUNTIME)
    static @interface Shared {
    }

    @Singleton
    @Requires(property = "spec.name", value = "DataLoaderRegistryLifecycleSpec")
    static class SharedScope extends AbstractConcurrentCustomScope<Shared> {
        private final Map<BeanIdentifier, CreatedBean<?>> beans = new ConcurrentHashMap<>()

        SharedScope() {
            super(Shared)
        }

        @Override
        protected Map<BeanIdentifier, CreatedBean<?>> getScopeMap(boolean forCreation) {
            beans
        }

        @Override
        boolean isRunning() {
            true
        }

        @Override
        void close() {
            beans.clear()
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "DataLoaderRegistryLifecycleSpec")
    static class RegistryFactory {

        @Prototype
        @Bean(preDestroy = "close")
        @Requires(property = "registry.scope", value = "prototype")
        ClosingRegistry prototypeRegistry(Registries registries, Dependency dependency) {
            def registry = new ClosingRegistry()
            registries.created.add(registry)
            registry
        }

        @Shared
        @Bean(preDestroy = "close")
        @Requires(property = "registry.scope", value = "custom")
        ClosingRegistry sharedRegistry(Registries registries) {
            def registry = new ClosingRegistry()
            registries.created.add(registry)
            registry
        }

        @Singleton
        @Bean(preDestroy = "close")
        @Requires(property = "registry.scope", value = "singleton")
        ClosingRegistry singletonRegistry(Registries registries) {
            def registry = new ClosingRegistry()
            registries.created.add(registry)
            registry
        }

        @Bean
        @Singleton
        GraphQL graphQL(Registries registries) {
            def registry = new SchemaParser().parse("type Query { hello: String greeting: String pending: String } type Subscription { ticks: Int }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            // a value that comes only when a test gives it
                            .dataFetcher("pending", { registries.pending } as DataFetcher)
                            .dataFetcher("greeting", { env -> env.getDataLoader("greeting").load("world") } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription").dataFetcher("ticks", { Flux.range(1, 3) } as DataFetcher))
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
