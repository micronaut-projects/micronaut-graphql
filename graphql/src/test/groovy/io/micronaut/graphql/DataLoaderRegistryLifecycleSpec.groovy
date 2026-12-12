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
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import org.dataloader.DataLoaderRegistry
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CopyOnWriteArrayList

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

        void close() {
            closed = true
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "DataLoaderRegistryLifecycleSpec")
    static class Registries {
        final List<ClosingRegistry> created = new CopyOnWriteArrayList<>()
    }

    @Factory
    @Requires(property = "spec.name", value = "DataLoaderRegistryLifecycleSpec")
    static class RegistryFactory {

        @Prototype
        @Bean(preDestroy = "close")
        @Requires(property = "registry.scope", value = "prototype")
        ClosingRegistry prototypeRegistry(Registries registries) {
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
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("type Query { hello: String } type Subscription { ticks: Int }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("hello", { "world" } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription").dataFetcher("ticks", { Flux.range(1, 3) } as DataFetcher))
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
