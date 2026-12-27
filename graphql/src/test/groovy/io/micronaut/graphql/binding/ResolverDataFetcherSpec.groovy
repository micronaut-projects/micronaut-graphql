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
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.schema.DataFetchingEnvironment
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.DataFetchingFieldSelectionSet
import graphql.schema.FieldCoordinates
import graphql.schema.GraphQLSchema
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.DataLoaderRegistrar
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Argument
import io.micronaut.graphql.annotation.ContextValue
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.GraphQLName
import io.micronaut.graphql.annotation.Query
import io.micronaut.http.HttpRequest
import jakarta.inject.Singleton
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.jspecify.annotations.Nullable
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

class ResolverDataFetcherSpec extends Specification {

    static final String SPEC = "ResolverDataFetcherSpec"

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "a parameter takes what its type or annotation names of the operation: #query"() {
        when:
        ExecutionResult result = execute("{ value: $query }", [tenant: "acme", limit: "7"])

        then:
        result.errors.isEmpty()
        result.getData() == [value: expected]

        where:
        query                                | expected
        "environment"                        | "environment of Query"
        "graphQLContext"                     | "acme"
        "selection { name nested { name } }" | [name: "name,nested,nested/name", nested: null]
        "locale"                             | "fr"
        "request"                            | "{ value: request }"
        "httpRequest"                        | "/graphql"
        "tenant"                             | "acme"
        "namedValue"                         | "acme"
        "convertedValue"                     | 7
        "missingValue"                       | "null"
        "missingOptional"                    | "Optional.empty"
        'loader(id: "1")'                    | "loader 1"
        'loaderByArgument(id: "1")'          | "loader 1"
        'loaderByName(id: "1")'              | "loader 1"
        'renamed(first: "1", second: "2")'   | "1 2"
    }

    void "a primitive parameter whose context value is missing fails, and names the value"() {
        given:
        GraphQLSchema schema = context.getBean(GraphQL).graphQLSchema
        def definition = schema.queryType.getFieldDefinition("convertedValue")
        def fetcher = schema.codeRegistry.getDataFetcher(FieldCoordinates.coordinates("Query", "convertedValue"), definition)

        when:
        fetcher.get(DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
                .graphQLContext(GraphQLContext.newContext().build())
                .fieldDefinition(definition)
                .fieldType(definition.type)
                .build())

        then:
        def e = thrown(IllegalStateException)
        e.message == "Missing required @ContextValue('limit') for primitive parameter max"
    }

    private ExecutionResult execute(String query, Map<String, Object> values) {
        GraphQLRequest request = GraphQLRequest.builder(query)
                .locale(Locale.FRENCH)
                .httpRequest(HttpRequest.GET("/graphql"))
                .build()
        request.configureExecutionInput { it.graphQLContext { builder -> builder.of(values) } }
        return context.getBean(GraphQLExecutor).execute(request).toCompletableFuture().join()
    }

    @Introspected
    static record Selection(String name, @Nullable Selection nested) {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer, DataLoaderRegistrar {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query {
                    environment: String, graphQLContext: String, selection: Selection, locale: String
                    request: String, httpRequest: String
                    tenant: String, namedValue: String, convertedValue: Int, missingValue: String, missingOptional: String
                    loader(id: ID!): String, loaderByArgument(id: ID!): String, loaderByName(id: ID!): String
                    renamed(first: String, second: String): String
                }
                type Selection { name: String, nested: Selection }
            """))
        }

        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            registry.register("names", DataLoaderFactory.newDataLoader { List<String> keys ->
                CompletableFuture.completedFuture(keys.collect { "loader " + it })
            })
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {

        @Query
        String environment(DataFetchingEnvironment environment) {
            return environment.field.name + " of " + environment.parentType.name
        }

        @Query
        String graphQLContext(GraphQLContext context) {
            return context.get("tenant")
        }

        @Query
        Selection selection(DataFetchingFieldSelectionSet selection) {
            return new Selection(selection.fields*.qualifiedName.join(","), null)
        }

        @Query
        String locale(Locale locale) {
            return locale.toString()
        }

        @Query
        String request(GraphQLRequest request) {
            return request.document
        }

        @Query
        String httpRequest(HttpRequest<?> request) {
            return request.path
        }

        @Query
        String tenant(@ContextValue String tenant) {
            return tenant
        }

        @Query
        String namedValue(@ContextValue("tenant") String name) {
            return name
        }

        @Query
        int convertedValue(@ContextValue("limit") int max) {
            return max
        }

        @Query
        String missingValue(@ContextValue @Nullable String missing) {
            return String.valueOf(missing)
        }

        @Query
        String missingOptional(@ContextValue Optional<String> missing) {
            return missing.toString()
        }

        @Query
        CompletableFuture<String> loader(String id, DataLoader<String, String> names) {
            return names.load(id)
        }

        @Query
        CompletableFuture<String> loaderByArgument(String id, @Argument("names") DataLoader<String, String> loader) {
            return loader.load(id)
        }

        @Query
        CompletableFuture<String> loaderByName(String id, @GraphQLName("names") DataLoader<String, String> loader) {
            return loader.load(id)
        }

        @Query
        String renamed(@Argument("first") String a, @GraphQLName("second") String b) {
            return a + " " + b
        }
    }
}
