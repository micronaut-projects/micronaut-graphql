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

import graphql.GraphQLContext
import graphql.GraphqlErrorException
import graphql.TypeResolutionEnvironment
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.type.Argument
import io.micronaut.graphql.DataLoaderRegistrar
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Argument as GraphQLArgument
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.GraphQLName
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.runtime.context.scope.Refreshable
import jakarta.inject.Singleton
import org.dataloader.BatchLoaderEnvironment
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.jspecify.annotations.Nullable
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger

class BindingRemediationSpec extends Specification {

    void "input converter enforces maximum nesting depth"() {
        given:
        def converter = new InputConverter(ConversionService.SHARED)
        Map<String, Object> root = [:]
        Map<String, Object> current = root
        for (int i = 0; i <= InputConverter.MAX_DEPTH; i++) {
            Map<String, Object> next = [:]
            current.put("child", next)
            current = next
        }

        when:
        converter.convert(root, Argument.of(RecursiveNode))

        then:
        def ex = thrown(GraphqlErrorException)
        ex.errorType == GraphQLErrorType.BAD_REQUEST
    }

    void "input converter binds optional primitive wrappers"() {
        given:
        def converter = new InputConverter(ConversionService.SHARED)
        def boxArg = Argument.of(PrimitiveWrappersBox)

        when:
        PrimitiveWrappersBox box = (PrimitiveWrappersBox) converter.convert([count: 7, large: 99L, ratio: 2.5d], boxArg)
        PrimitiveWrappersBox emptyBox = (PrimitiveWrappersBox) converter.convert([:], boxArg)

        then:
        box.count() == OptionalInt.of(7)
        box.large() == OptionalLong.of(99L)
        box.ratio() == OptionalDouble.of(2.5d)

        emptyBox.count() == OptionalInt.empty()
        emptyBox.large() == OptionalLong.empty()
        emptyBox.ratio() == OptionalDouble.empty()
    }

    void "class name type resolver ignores empty GraphQLName and resolves proxy interfaces"() {
        given:
        def schema = new SchemaGenerator().makeExecutableSchema(
                new graphql.schema.idl.SchemaParser().parse("""
                    interface Node { id: ID! }
                    type NamedItem implements Node { id: ID! }
                    type EmptyNamedItem implements Node { id: ID! }
                    type Query { node: Node }
                """),
                graphql.schema.idl.RuntimeWiring.newRuntimeWiring()
                        .type("Node") { it.typeResolver(new ClassNameTypeResolver([:])) }
                        .build()
        )
        def proxy = Proxy.newProxyInstance(
                getClass().classLoader,
                [NamedItemInterface] as Class<?>[],
                { p, m, a -> null }
        )
        def env1 = Mock(TypeResolutionEnvironment) {
            getObject() >> new EmptyNamedItem()
            getSchema() >> schema
        }
        def env2 = Mock(TypeResolutionEnvironment) {
            getObject() >> proxy
            getSchema() >> schema
        }

        expect:
        new ClassNameTypeResolver([:]).getType(env1)?.name == "EmptyNamedItem"
        new ClassNameTypeResolver([:]).getType(env2)?.name == "NamedItem"
    }

    void "graphQL api supports scoped proxies, executable schema factory, registry configurer, batched context and named dataloader"() {
        given:
        ApplicationContext ctx = ApplicationContext.run(["spec.name": "BindingRemediationSpec"])
        def hooks = ctx.getBean(RemediationHooks)

        when:
        def executor = ctx.getBean(GraphQLExecutor)
        def request = GraphQLRequest.builder("""
            {
                scopedCount
                fromLoader(id: "k1")
                items { id batchedValue emptyBatchedValue }
            }
        """).build()
        request.configureExecutionInput { it.graphQLContext { ctxBuilder -> ctxBuilder.of("traceTag", "ctx") } }
        def result = executor.execute(request).toCompletableFuture().join()

        then:
        hooks.schemaFactoryInvoked
        result.errors.isEmpty()
        result.getData()["scopedCount"] >= 1
        result.getData()["fromLoader"] == "loaded:k1"
        result.getData()["items"] == [
                [id: "1", batchedValue: "ctx:1", emptyBatchedValue: null],
                [id: "2", batchedValue: "ctx:2", emptyBatchedValue: null]
        ]

        cleanup:
        ctx.close()
    }

    @Introspected
    static class RecursiveNode {
        @Nullable RecursiveNode child
    }

    @Introspected
    static record PrimitiveWrappersBox(
            OptionalInt count,
            OptionalLong large,
            OptionalDouble ratio) {
    }

    @GraphQLName("")
    static class EmptyNamedItem {
    }

    @GraphQLName("NamedItem")
    static interface NamedItemInterface {
        String getId()
    }

    @Introspected
    static record Item(String id) {
    }

    @Singleton
    @Requires(property = "spec.name", value = "BindingRemediationSpec")
    static class RemediationHooks implements TypeDefinitionRegistryConfigurer, ExecutableSchemaFactory, DataLoaderRegistrar {

        boolean schemaFactoryInvoked = false

        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new graphql.schema.idl.SchemaParser().parse("""
                type Query {
                    scopedCount: Int!
                    items: [Item!]!
                    fromLoader(id: ID!): String
                }
                type Item {
                    id: ID!
                    batchedValue: String
                    emptyBatchedValue: String
                }
            """))
        }

        @Override
        graphql.schema.GraphQLSchema build(TypeDefinitionRegistry registry, graphql.schema.idl.RuntimeWiring wiring) {
            schemaFactoryInvoked = true
            return new SchemaGenerator().makeExecutableSchema(registry, wiring)
        }

        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            registry.register("customItems", DataLoaderFactory.newDataLoader { List<String> keys ->
                CompletableFuture.completedFuture(keys.collect { "loaded:" + it })
            })
        }
    }

    @GraphQLApi
    @Refreshable
    @Requires(property = "spec.name", value = "BindingRemediationSpec")
    static class ScopedApi {
        private final AtomicInteger counter = new AtomicInteger()

        @Query
        int scopedCount() {
            return counter.incrementAndGet()
        }

        @Query
        Flux<Item> items() {
            return Flux.just(new Item("1"), new Item("2"))
        }

        @Query
        CompletableFuture<String> fromLoader(
                String id,
                @GraphQLArgument("customItems") DataLoader<String, String> loader) {
            return loader.load(id)
        }

        @Field(type = "Item")
        @Batched
        List<@Nullable String> batchedValue(@Source List<Item> items, BatchLoaderEnvironment env) {
            String tag = ((GraphQLContext) env.getContext()).get("traceTag")
            return items.collect { "${tag}:${it.id()}".toString() }
        }

        @Field(type = "Item")
        @Batched
        List<@Nullable String> emptyBatchedValue(@Source List<Item> items) {
            return []
        }
    }
}
