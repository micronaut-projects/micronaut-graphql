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
import graphql.ExecutionInput
import io.micronaut.context.annotation.Primary
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLExecutionInputCustomizer
import io.micronaut.http.MutableHttpResponse
import org.reactivestreams.Publisher
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpRequest
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.security.Principal

/**
 * A resolver method of a schema of SDL files may take the user of the request.
 */
class PrincipalParameterSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": "PrincipalParameterSpec"])

    void "the user of the request is bound to a parameter of a resolver method: #user"() {
        given:
        MutableHttpRequest<?> httpRequest = HttpRequest.POST("/graphql", "")
        if (user != null) {
            httpRequest.setUserPrincipal({ -> user } as Principal)
        }
        GraphQLRequest request = GraphQLRequest.builder("{ whoami maybe optional items { owner } }").httpRequest(httpRequest).build()

        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(request).toCompletableFuture().join()

        then:
        result.data == [whoami: whoami, maybe: name, optional: name, items: [[owner: name]]]
        result.errors*.errorType == errors
        result.errors*.path == (errors.isEmpty() ? [] : [["whoami"]])

        where:
        user    | whoami  | name        | errors
        "alice" | "alice" | "alice"     | []
        null    | null    | "anonymous" | [GraphQLErrorType.UNAUTHORIZED]
    }

    void "a batched resolver method sees the user of the HTTP request that a customizer supplies, as the others do"() {
        given: "a customizer that replaces the HTTP request of the operation with one of bob"
        ApplicationContext customized = ApplicationContext.run(["spec.name": "PrincipalParameterSpec", "spec.bob-customizer": true])
        MutableHttpRequest<?> httpRequest = HttpRequest.POST("/graphql", "")
        httpRequest.setUserPrincipal({ -> "alice" } as Principal)
        GraphQLRequest request = GraphQLRequest.builder("{ whoami items { owner } }").httpRequest(httpRequest).build()

        when:
        ExecutionResult result = customized.getBean(GraphQLExecutor).execute(request).toCompletableFuture().join()

        then:
        result.errors.isEmpty()
        result.data == [whoami: "bob", items: [[owner: "bob"]]]

        cleanup:
        customized.close()
    }

    void "a request without an HTTP request has no user"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ maybe whoami }").build())
                .toCompletableFuture().join()

        then:
        result.data == [maybe: "anonymous", whoami: null]
        result.errors*.errorType == [GraphQLErrorType.UNAUTHORIZED]
    }

    @Introspected
    static record Item(String id) {
    }

    @Singleton
    @Primary
    @Requires(property = "spec.name", value = "PrincipalParameterSpec")
    @Requires(property = "spec.bob-customizer")
    static class BobCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest, MutableHttpResponse<String> httpResponse) {
            MutableHttpRequest<?> bob = HttpRequest.POST("/graphql", "")
            bob.setUserPrincipal({ -> "bob" } as Principal)
            executionInput.graphQLContext.put(HttpRequest, bob)
            return Publishers.just(executionInput)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "PrincipalParameterSpec")
    static class Schema implements TypeDefinitionRegistryConfigurer {

        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query { whoami: String maybe: String! optional: String! items: [Item!]! }
                type Item { id: ID! owner: String! }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "PrincipalParameterSpec")
    static class Api {

        @Query
        @Nullable String whoami(Principal principal) {
            return principal.name
        }

        @Query
        String maybe(@Nullable Principal principal) {
            return principal == null ? "anonymous" : principal.name
        }

        @Query
        String optional(Optional<Principal> principal) {
            return principal.map(Principal::getName).orElse("anonymous")
        }

        @Query
        List<Item> items() {
            return [new Item("1")]
        }

        @Field(type = "Item")
        @Batched
        Map<Item, String> owner(@Source List<Item> items, @Nullable Principal principal) {
            return items.collectEntries { [(it): principal == null ? "anonymous" : principal.name] }
        }
    }
}
