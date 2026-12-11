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
package io.micronaut.graphql.persisted

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.BeanProvider
import io.micronaut.graphql.GraphQLExecutionConfiguration
import io.micronaut.graphql.GraphQLInterceptor
import io.micronaut.graphql.GraphQLRequest
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit

/**
 * The stages of the interceptor, without an application.
 */
class PersistedDocumentInterceptorSpec extends Specification {

    static final String HELLO = "{ hello }"

    CompletableFuture<ExecutionResult> execution = new CompletableFuture<>()
    List<GraphQLRequest> proceeded = []
    GraphQLInterceptor.Chain chain = { GraphQLRequest request ->
        proceeded << request
        return execution
    } as GraphQLInterceptor.Chain

    void "registering a document returns the stage of the execution, so that cancelling it cancels the execution"() {
        given:
        def interceptor = interceptor([] as List<PersistedDocumentStore>)
        def request = GraphQLRequest.builder(HELLO).extensions([persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]).build()

        when:
        CompletionStage<ExecutionResult> result = interceptor.intercept(request, chain)

        then:
        result.is(execution)
    }

    void "cancelling the stage while a store looks up the document cancels the lookup, and the execution never starts"() {
        given:
        CompletableFuture<String> lookup = new CompletableFuture<>()
        def interceptor = interceptor([{ String id -> lookup } as PersistedDocumentStore])
        def request = GraphQLRequest.builder("").documentId("hello").build()

        when:
        CompletionStage<ExecutionResult> result = interceptor.intercept(request, chain)
        result.toCompletableFuture().cancel(false)

        then:
        lookup.isCancelled()
        proceeded.isEmpty()
    }

    void "cancelling the stage after a store found the document cancels the execution"() {
        given:
        CompletableFuture<String> lookup = new CompletableFuture<>()
        def interceptor = interceptor([{ String id -> lookup } as PersistedDocumentStore])
        def request = GraphQLRequest.builder("").documentId("hello").build()

        when:
        CompletionStage<ExecutionResult> result = interceptor.intercept(request, chain)
        lookup.complete(HELLO)
        result.toCompletableFuture().cancel(false)

        then:
        proceeded*.document == [HELLO]
        execution.isCancelled()
    }

    void "cancelling the stage while the second store looks up the document cancels its lookup"() {
        given:
        CompletableFuture<String> second = new CompletableFuture<>()
        def interceptor = interceptor([
                { String id -> CompletableFuture.completedFuture(null) } as PersistedDocumentStore,
                { String id -> second } as PersistedDocumentStore])

        when:
        CompletionStage<ExecutionResult> result = interceptor.intercept(GraphQLRequest.builder("").documentId("hello").build(), chain)
        result.toCompletableFuture().cancel(false)

        then:
        second.isCancelled()
        proceeded.isEmpty()
    }

    void "a version that is not exactly 1 is rejected: #version"() {
        given:
        def interceptor = interceptor([] as List<PersistedDocumentStore>)
        def request = GraphQLRequest.builder("").extensions([persistedQuery: [version: version, sha256Hash: DocumentIds.sha256(HELLO)]]).build()

        expect:
        interceptor.intercept(request, chain).toCompletableFuture().join().errors[0].message ==
                "The persistedQuery extension must have version 1 and a SHA-256 sha256Hash"

        where:
        version << [new BigDecimal("1.00000000000000001"), 1.5d, 2, Double.NaN]
    }

    void "a document over the token limit of the execution is not registered"() {
        given:
        def execution = new GraphQLExecutionConfiguration()
        execution.limits.maxTokens = 2
        def interceptor = interceptor([] as List<PersistedDocumentStore>, execution)
        def extensions = [persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]

        when:
        interceptor.intercept(GraphQLRequest.builder(HELLO).extensions(extensions).build(), chain)
        ExecutionResult lookup = interceptor.intercept(GraphQLRequest.builder("").extensions(extensions).build(), chain).toCompletableFuture().join()

        then:
        lookup.errors[0].message == "PersistedQueryNotFound"
    }

    void "the first store that has a document gives it"() {
        given:
        def interceptor = interceptor([
                { String id -> CompletableFuture.completedFuture(null) } as PersistedDocumentStore,
                { String id -> CompletableFuture.supplyAsync { id == "hello" ? HELLO : null } } as PersistedDocumentStore])

        when:
        def result = interceptor.intercept(GraphQLRequest.builder("").documentId("hello").build(), chain).toCompletableFuture()
        execution.complete(ExecutionResult.newExecutionResult().data([hello: "world"]).build())

        then:
        result.get(5, TimeUnit.SECONDS).data == [hello: "world"]
        proceeded*.document == [HELLO]
    }

    void "when only trusted documents may be executed, a store's document under the hash must be the document that is sent"() {
        given:
        def configuration = new PersistedDocumentsConfiguration(trustedOnly: true)
        // a store whose identifiers look like digests, but are not
        def store = { String id -> CompletableFuture.completedFuture("{ other }") } as PersistedDocumentStore
        def interceptor = new PersistedDocumentInterceptor([store], graphQL(), configuration, new GraphQLExecutionConfiguration())

        when:
        ExecutionResult result = interceptor.intercept(GraphQLRequest.builder(HELLO).build(), chain).toCompletableFuture().join()

        then:
        proceeded.isEmpty()
        result.errors[0].message == "Only persisted documents may be executed"
    }

    private PersistedDocumentInterceptor interceptor(List<PersistedDocumentStore> stores,
                                                     GraphQLExecutionConfiguration execution = new GraphQLExecutionConfiguration()) {
        return new PersistedDocumentInterceptor(stores, graphQL(), new PersistedDocumentsConfiguration(), execution)
    }

    private static BeanProvider<GraphQL> graphQL() {
        def registry = new SchemaParser().parse("type Query { hello: String }")
        def wiring = RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("hello", { "world" } as DataFetcher))
                .build()
        GraphQL graphQL = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        return { -> graphQL } as BeanProvider<GraphQL>
    }
}
