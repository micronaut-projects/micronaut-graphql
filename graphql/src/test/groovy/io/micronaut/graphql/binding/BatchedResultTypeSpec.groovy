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

import graphql.ExecutionResult
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

class BatchedResultTypeSpec extends Specification {

    static final String SPEC = "BatchedResultTypeSpec"

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "a batch method can return a class of its own that extends CompletableFuture of a Map"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("{ items { id title } }").build())
                .toCompletableFuture().join()

        then: "each object gets the value of its key, whatever the order, and one without a key gets null"
        result.errors.isEmpty()
        result.<Map<String, Object>> getData() == [items: [[id: "1", title: "title 1"], [id: "2", title: null], [id: "3", title: "title 3"]]]
    }

    @Introspected
    static record Item(String id) {
    }

    static class Titles extends CompletableFuture<Map<Item, String>> {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query { items: [Item!]! }
                type Item { id: ID!, title: String }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        List<Item> items() {
            return [new Item("1"), new Item("2"), new Item("3")]
        }

        @Field
        @Batched
        Titles title(@Source List<Item> items) {
            Titles titles = new Titles()
            titles.complete(items.reverse().findAll { it.id() != "2" }.collectEntries { [(it): "title " + it.id()] } as Map<Item, String>)
            return titles
        }
    }
}
