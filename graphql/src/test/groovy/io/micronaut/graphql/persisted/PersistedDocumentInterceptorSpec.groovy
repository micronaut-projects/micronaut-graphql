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
import io.micronaut.core.propagation.PropagatedContextConfiguration
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLExecutionConfiguration
import io.micronaut.graphql.GraphQLInterceptor
import io.micronaut.graphql.GraphQLRequest
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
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
        result.toCompletableFuture().cancel(false)

        then:
        execution.isCancelled()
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

    void "a lookup that runs past the execution timeout is answered with a TIMEOUT error, and cancelled: #description"() {
        given:
        CompletableFuture<String> lookup = new CompletableFuture<>()
        def interceptor = interceptor([{ String id -> lookup } as PersistedDocumentStore],
                new GraphQLExecutionConfiguration(timeout: Duration.ofMillis(100)))

        when:
        ExecutionResult result = interceptor.intercept(request, chain).toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.errors*.errorType == [GraphQLErrorType.TIMEOUT]
        result.errors[0].message == "The operation did not complete within PT0.1S"
        proceeded.isEmpty()

        and: "the lookup is cancelled once the TIMEOUT answer has completed the result"
        new PollingConditions(timeout: 5).eventually {
            assert lookup.isCancelled()
        }

        where:
        description           | request
        "by its identifier"   | GraphQLRequest.builder("").documentId("hello").build()
        "by its hash alone"   | GraphQLRequest.builder("").extensions([persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]).build()
    }

    void "a lookup that completes within the execution timeout executes the document"() {
        given:
        CompletableFuture<String> lookup = new CompletableFuture<>()
        def interceptor = interceptor([{ String id -> lookup } as PersistedDocumentStore],
                new GraphQLExecutionConfiguration(timeout: Duration.ofMillis(500)))

        when:
        def result = interceptor.intercept(GraphQLRequest.builder("").documentId("hello").build(), chain).toCompletableFuture()
        lookup.complete(HELLO)
        Thread.sleep(700)
        execution.complete(ExecutionResult.newExecutionResult().data([hello: "world"]).build())

        then: "the interceptor does not limit the execution itself, whose deadline the executor enforces"
        result.get(5, TimeUnit.SECONDS).data == [hello: "world"]
        proceeded*.document == [HELLO]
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

    void "a request that is intercepted again keeps its configurers: each execution records its schema on a copy"() {
        given:
        def interceptor = interceptor([] as List<PersistedDocumentStore>)
        def request = GraphQLRequest.builder(HELLO).extensions([persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]).build()

        when: "the same request is intercepted twice, as a retry after a failed execution would"
        interceptor.intercept(request, chain)
        interceptor.intercept(request, chain)

        then:
        request.executionInputConfigurers.isEmpty()
        proceeded.size() == 2
        !proceeded[0].is(request)
        !proceeded[1].is(request)
        proceeded*.executionInputConfigurers*.size() == [1, 1]
    }

    void "a document over the token limit of the execution is not registered"() {
        given:
        def limits = new GraphQLExecutionConfiguration()
        limits.limits.maxTokens = 2
        def interceptor = interceptor([] as List<PersistedDocumentStore>, limits)
        def extensions = [persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]

        when: "the execution succeeds, and the registration has run"
        CompletionStage<ExecutionResult> registration = interceptor.intercept(GraphQLRequest.builder(HELLO).extensions(extensions).build(), chain)
        execution.complete(ExecutionResult.newExecutionResult().data([hello: "world"]).build())
        registration.toCompletableFuture().get(5, TimeUnit.SECONDS)
        ExecutionResult lookup = interceptor.intercept(GraphQLRequest.builder("").extensions(extensions).build(), chain).toCompletableFuture().join()

        then:
        lookup.errors[0].message == "PersistedQueryNotFound"
    }

    void "maxSize <= 0 disables APQ caching, oversized APQ is rejected, aborted executions do not register, and PropagatedContext is kept"() {
        given:
        def disabledConfig = new PersistedDocumentsConfiguration()
        disabledConfig.automatic.maxSize = 0
        def disabledInterceptor = new PersistedDocumentInterceptor([], graphQL(), disabledConfig, new GraphQLExecutionConfiguration())
        def extensions = [persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]
        def okChain = { GraphQLRequest req -> CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([hello: "world"]).build()) } as GraphQLInterceptor.Chain

        when: "maxSize == 0"
        disabledInterceptor.intercept(GraphQLRequest.builder(HELLO).extensions(extensions).build(), okChain).toCompletableFuture().join()
        ExecutionResult miss = disabledInterceptor.intercept(GraphQLRequest.builder("").extensions(extensions).build(), okChain).toCompletableFuture().join()

        then: "nothing can be registered, which a client is told so that it stops sending hashes"
        miss.errors[0].message == "PersistedQueryNotSupported"

        when: "oversized APQ document"
        def smallConfig = new PersistedDocumentsConfiguration()
        smallConfig.automatic.maxDocumentLength = 4
        def smallInterceptor = new PersistedDocumentInterceptor([], graphQL(), smallConfig, new GraphQLExecutionConfiguration())
        ExecutionResult tooLarge = smallInterceptor.intercept(GraphQLRequest.builder(HELLO).extensions(extensions).build(), okChain).toCompletableFuture().join()

        then:
        tooLarge.errors[0].message.contains("maximum length")

        when: "aborted execution without data does not register"
        def validatingInterceptor = interceptor([] as List<PersistedDocumentStore>)
        def abortedChain = { GraphQLRequest req ->
            CompletableFuture.completedFuture(ExecutionResult.newExecutionResult()
                    .addError(graphql.GraphqlErrorBuilder.newError().message("validation error").build()).build())
        } as GraphQLInterceptor.Chain
        validatingInterceptor.intercept(GraphQLRequest.builder(HELLO).extensions(extensions).build(), abortedChain).toCompletableFuture().join()
        ExecutionResult afterAbort = validatingInterceptor.intercept(GraphQLRequest.builder("").extensions(extensions).build(), okChain).toCompletableFuture().join()

        then:
        afterAbort.errors[0].message == "PersistedQueryNotFound"

        when: "long unknown documentId error truncates reflected id"
        String longId = "z" * 120
        ExecutionResult notFound = validatingInterceptor.intercept(GraphQLRequest.builder("").documentId(longId).build(), okChain).toCompletableFuture().join()

        then:
        notFound.errors[0].message.length() < 120
        notFound.errors[0].message.endsWith("...")

        when: "PropagatedContext is preserved across async store lookup"
        def ctxInterceptor = interceptor([{ String id -> CompletableFuture.supplyAsync { HELLO } } as PersistedDocumentStore])
        TestContextElement seen = null
        def elem = new TestContextElement("val")
        CompletableFuture<ExecutionResult> ctxFuture = io.micronaut.core.propagation.PropagatedContext.empty().plus(elem).propagate({
            ctxInterceptor.intercept(GraphQLRequest.builder("").documentId("hello").build(), { GraphQLRequest req ->
                seen = io.micronaut.core.propagation.PropagatedContext.get().find(TestContextElement).orElse(null)
                CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([hello: "world"]).build())
            } as GraphQLInterceptor.Chain).toCompletableFuture()
        } as java.util.function.Supplier<CompletableFuture<ExecutionResult>>)
        def ctxResult = ctxFuture.join()

        then:
        ctxResult.data == [hello: "world"]
        seen?.value == "val"
    }

    void "a schema that cannot be read after the response completes the stage with the response, and registers nothing"() {
        given:
        def broken = { -> throw new IllegalStateException("no schema") } as BeanProvider<GraphQL>
        def interceptor = new PersistedDocumentInterceptor([], broken, new PersistedDocumentsConfiguration(), new GraphQLExecutionConfiguration())
        def extensions = [persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]
        def okChain = { GraphQLRequest req -> CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([hello: "world"]).build()) } as GraphQLInterceptor.Chain

        when:
        ExecutionResult result = interceptor.intercept(GraphQLRequest.builder(HELLO).extensions(extensions).build(), okChain)
                .toCompletableFuture().get(5, TimeUnit.SECONDS)
        ExecutionResult hashOnly = interceptor.intercept(GraphQLRequest.builder("").extensions(extensions).build(), okChain)
                .toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.data == [hello: "world"]
        hashOnly.errors[0].message == "PersistedQueryNotFound"
    }

    void "the length limit applies only to a document that would be registered: #description"() {
        given:
        def configuration = new PersistedDocumentsConfiguration(trustedOnly: trustedOnly)
        configuration.automatic.enabled = registration
        configuration.automatic.maxDocumentLength = 4
        def store = { String id -> CompletableFuture.completedFuture(id == DocumentIds.sha256(HELLO) ? HELLO : null) } as PersistedDocumentStore
        def interceptor = new PersistedDocumentInterceptor([store], graphQL(), configuration, new GraphQLExecutionConfiguration())
        def okChain = { GraphQLRequest req -> CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([hello: "world"]).build()) } as GraphQLInterceptor.Chain
        def request = GraphQLRequest.builder(HELLO)
        if (withHash) {
            request.extensions([persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]])
        }

        when:
        ExecutionResult result = interceptor.intercept(request.build(), okChain).toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.errors.isEmpty()
        result.data == [hello: "world"]

        where:
        description                                  | trustedOnly | registration | withHash
        "a trusted document, with its hash"          | true        | true         | true
        "a trusted document, without its hash"       | true        | true         | false
        "registration turned off, with the hash"     | false       | false        | true
    }

    void "with registration on, an oversized trusted document runs whether it is sent by its hash alone or with its hash: #description"() {
        given:
        def configuration = new PersistedDocumentsConfiguration()
        configuration.automatic.maxDocumentLength = 4
        def store = { String id -> CompletableFuture.completedFuture(id == DocumentIds.sha256(HELLO) ? HELLO : null) } as PersistedDocumentStore
        def interceptor = new PersistedDocumentInterceptor([store], graphQL(), configuration, new GraphQLExecutionConfiguration())
        List<String> documents = []
        def okChain = { GraphQLRequest req ->
            documents << req.document
            CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([hello: "world"]).build())
        } as GraphQLInterceptor.Chain
        def request = GraphQLRequest.builder(document).extensions([persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]).build()

        when:
        ExecutionResult result = interceptor.intercept(request, okChain).toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.errors.isEmpty()
        result.data == [hello: "world"]
        documents == [HELLO]

        where:
        description           | document
        "by its hash alone"   | ""
        "with its hash"       | HELLO
    }

    void "an oversized document that is not trusted is rejected when it would be registered"() {
        given:
        def configuration = new PersistedDocumentsConfiguration()
        configuration.automatic.maxDocumentLength = 4
        def store = { String id -> CompletableFuture.completedFuture(null) } as PersistedDocumentStore
        def interceptor = new PersistedDocumentInterceptor([store], graphQL(), configuration, new GraphQLExecutionConfiguration())
        def request = GraphQLRequest.builder(HELLO).extensions([persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]).build()

        when:
        ExecutionResult result = interceptor.intercept(request, chain).toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.errors[0].message == "The persistedQuery document exceeds the maximum length of 4"
        proceeded.isEmpty()
    }

    void "a store asked after another store's lookup completed on another thread runs in the request's context: #mode"() {
        given:
        PropagatedContextConfiguration.set(mode)
        TestContextElement seen = null
        CompletableFuture<String> firstLookup = new CompletableFuture<>()
        def interceptor = interceptor([
                { String id -> firstLookup } as PersistedDocumentStore,
                { String id ->
                    seen = io.micronaut.core.propagation.PropagatedContext.getOrEmpty().find(TestContextElement).orElse(null)
                    CompletableFuture.completedFuture(HELLO)
                } as PersistedDocumentStore])
        def okChain = { GraphQLRequest req -> CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([hello: "world"]).build()) } as GraphQLInterceptor.Chain

        when:
        CompletableFuture<ExecutionResult> future = io.micronaut.core.propagation.PropagatedContext.empty().plus(new TestContextElement("request")).propagate({
            interceptor.intercept(GraphQLRequest.builder("").documentId("hello").build(), okChain).toCompletableFuture()
        } as java.util.function.Supplier<CompletableFuture<ExecutionResult>>)
        Thread other = Thread.start { firstLookup.complete(null) }
        other.join()

        then: "the first lookup completed on another thread after intercept returned"
        future.get(5, TimeUnit.SECONDS).data == [hello: "world"]
        seen?.value == "request"

        cleanup:
        PropagatedContextConfiguration.reset()

        where:
        mode << PropagatedContextConfiguration.Mode.values()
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

    static final class TestContextElement implements io.micronaut.core.propagation.ThreadPropagatedContextElement<String> {
        final String value

        TestContextElement(String value) {
            this.value = value
        }

        @Override
        String updateThreadContext() {
            return value
        }

        @Override
        void restoreThreadContext(String oldState) {
        }
    }
}
