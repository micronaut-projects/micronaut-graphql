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

import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.annotation.NonBlocking
import io.micronaut.core.type.Argument
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class ResolverContextPropagationSpec extends Specification {

    static final String SPEC = "ResolverContextPropagationSpec"

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ["spec.name": SPEC])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    void "resolvers below an async parent completed on another thread see the request it started in"() {
        when:
        Map<String, Object> response = client.toBlocking().retrieve(
                HttpRequest.POST("/graphql", [query: "{ parent { offloaded inline batched } }"]),
                Argument.mapOf(String, Object))

        then:
        response.errors == null
        response.data == [parent: [offloaded: "/graphql", inline: "/graphql", batched: "/graphql"]]
    }

    void "resolvers below a parent that another request's context completes do not see that request: #description"() {
        given:
        Api.ENTERED = new CompletableFuture<>()
        Api.FOREIGN = new CompletableFuture<>()

        when: "the parent is completed on a thread in the context of another request"
        CompletableFuture<Map<String, Object>> result = execute()
        Api.ENTERED.get(5, TimeUnit.SECONDS)
        ServerRequestContext.with(HttpRequest.GET("/other"), { -> Api.FOREIGN.complete(new Parent("f")) } as Runnable)

        then:
        result.get(5, TimeUnit.SECONDS) == [foreign: [offloaded: path, inline: path, batched: path]]

        where:
        description           | path       | execute
        "over HTTP"           | "/graphql" | { -> Mono.from(client.retrieve(HttpRequest.POST("/graphql", [query: QUERY]), Argument.mapOf(String, Object))).map { it.data as Map }.toFuture() }
        "without any context" | "none"     | { -> server.applicationContext.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(QUERY).build()).toCompletableFuture().thenApply { it.data as Map } }
    }

    static final String QUERY = "{ foreign { offloaded inline batched } }"

    static String currentPath() {
        return ServerRequestContext.currentRequest().map { it.path }.orElse("none")
    }

    @Introspected
    static record Parent(String id) {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query { parent: Parent foreign: Parent }
                type Parent { id: ID, offloaded: String, inline: String, batched: String }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        static volatile CompletableFuture<Void> ENTERED = new CompletableFuture<>()
        static volatile CompletableFuture<Parent> FOREIGN = new CompletableFuture<>()

        @Query
        CompletableFuture<Parent> foreign() {
            ENTERED.complete(null)
            return FOREIGN
        }

        @Query
        CompletableFuture<Parent> parent() {
            // completes later on a thread of the common pool, which has no request
            return CompletableFuture.supplyAsync({ new Parent("p") }, CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS))
        }

        @Field
        String offloaded(@Source Parent parent) {
            return currentPath()
        }

        @Field
        @NonBlocking
        String inline(@Source Parent parent) {
            return currentPath()
        }

        @Field
        @Batched
        List<String> batched(@Source List<Parent> parents) {
            return parents.collect { currentPath() }
        }
    }
}
