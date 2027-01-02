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

import graphql.GraphQL
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.graphql.DataLoaderRegistrar
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Argument
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.inject.Singleton
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

class DataLoaderStartupCheckSpec extends Specification {

    static final String SPEC = "DataLoaderStartupCheckSpec"

    void "startup fails when resolver requires DataLoader and no registrar exists"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

        when:
        context.getBean(GraphQL)

        then:
        def e = thrown(BeanInstantiationException)
        e.cause instanceof ConfigurationException
        e.cause.message.contains("'authorById'")
        e.cause.message.contains("Query.author")

        cleanup:
        context.close()
    }

    void "startup fails when registrars declare names and required DataLoader is missing"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.registrar": "wrong"
        ])

        when:
        context.getBean(GraphQL)

        then:
        def e = thrown(BeanInstantiationException)
        e.cause instanceof ConfigurationException
        e.cause.message.contains("'authorById'")
        e.cause.message.contains("bookById")

        cleanup:
        context.close()
    }

    void "startup succeeds when registrar declares the required DataLoader name"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.registrar": "match"
        ])

        when:
        GraphQL graphQL = context.getBean(GraphQL)

        then:
        graphQL != null

        cleanup:
        context.close()
    }

    void "startup succeeds when a registrar does not declare names statically"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.registrar": "dynamic"
        ])

        when:
        GraphQL graphQL = context.getBean(GraphQL)

        then:
        graphQL != null

        cleanup:
        context.close()
    }

    void "startup succeeds when check is disabled"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.schema.check-data-loaders": "false"
        ])

        when:
        GraphQL graphQL = context.getBean(GraphQL)

        then:
        graphQL != null

        cleanup:
        context.close()
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query {
                    author(id: ID!): String
                }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        CompletionStage<String> author(String id, @Argument("authorById") DataLoader<String, String> loader) {
            return loader.load(id)
        }
    }

    @Singleton
    @Requires(property = "spec.registrar", value = "wrong")
    static class WrongRegistrar implements DataLoaderRegistrar {
        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            registry.register("bookById", DataLoaderFactory.newDataLoader({ ids -> CompletableFuture.completedFuture(ids) } as org.dataloader.BatchLoader))
        }

        @Override
        Set<String> getDataLoaderNames() {
            return Set.of("bookById")
        }
    }

    @Singleton
    @Requires(property = "spec.registrar", value = "match")
    static class MatchingRegistrar implements DataLoaderRegistrar {
        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            registry.register("authorById", DataLoaderFactory.newDataLoader({ ids -> CompletableFuture.completedFuture(ids) } as org.dataloader.BatchLoader))
        }

        @Override
        Set<String> getDataLoaderNames() {
            return Set.of("authorById")
        }
    }

    @Singleton
    @Requires(property = "spec.registrar", value = "dynamic")
    static class DynamicRegistrar implements DataLoaderRegistrar {
        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            registry.register("authorById", DataLoaderFactory.newDataLoader({ ids -> CompletableFuture.completedFuture(ids) } as org.dataloader.BatchLoader))
        }
    }
}
