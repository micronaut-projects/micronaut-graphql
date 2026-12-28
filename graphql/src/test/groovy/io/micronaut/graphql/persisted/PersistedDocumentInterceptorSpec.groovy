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

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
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
import org.slf4j.LoggerFactory
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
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

    void "a request with both a documentId and a persistedQuery extension is refused, without a lookup or an execution"() {
        given:
        List<String> lookups = []
        def interceptor = interceptor([{ String id ->
            lookups << id
            CompletableFuture.completedFuture(HELLO)
        } as PersistedDocumentStore])
        def request = GraphQLRequest.builder("").documentId("hello")
                .extensions([persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]).build()

        when:
        def result = interceptor.intercept(request, chain).toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.errors*.errorType == [GraphQLErrorType.BAD_REQUEST]
        result.errors[0].message == "A request cannot have both a documentId and a persistedQuery extension"
        lookups.isEmpty()
        proceeded.isEmpty()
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

    void "a request whose document cannot be checked for a #error.class.simpleName is answered with the result of its execution, and registers nothing"() {
        given:
        def broken = { -> throw error } as BeanProvider<GraphQL>
        def interceptor = new PersistedDocumentInterceptor([], broken, new PersistedDocumentsConfiguration(), new GraphQLExecutionConfiguration())
        def extensions = [persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]
        Logger logger = (Logger) LoggerFactory.getLogger(PersistedDocumentInterceptor)
        def logs = new ListAppender<ILoggingEvent>()
        logs.start()
        logger.addAppender(logs)

        when:
        def result = interceptor.intercept(GraphQLRequest.builder(HELLO).extensions(extensions).build(), chain).toCompletableFuture()
        execution.complete(ExecutionResult.newExecutionResult().data([hello: "world"]).build())

        then:
        result.get(1, TimeUnit.SECONDS).data == [hello: "world"]
        logs.list.size() == 1
        logs.list[0].throwableProxy.className == error.class.name

        when:
        def hashOnly = interceptor.intercept(GraphQLRequest.builder("").extensions(extensions).build(), chain).toCompletableFuture()

        then:
        hashOnly.get(1, TimeUnit.SECONDS).errors[0].message == "PersistedQueryNotFound"

        cleanup:
        logger.detachAppender(logs)

        where:
        error << [new StackOverflowError(), new NoClassDefFoundError("example/Missing")]
    }

    void "a request fails when #what throws an Error after a lookup on another thread"() {
        given:
        CompletableFuture<String> firstLookup = new CompletableFuture<>()
        def interceptor = interceptor([{ String id -> firstLookup } as PersistedDocumentStore, second as PersistedDocumentStore])

        when:
        def result = interceptor.intercept(GraphQLRequest.builder("").documentId("hello").build(), next as GraphQLInterceptor.Chain).toCompletableFuture()
        Thread.start { firstLookup.complete(null) }
        result.get(1, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause instanceof NoClassDefFoundError

        where:
        what                   | second                                                          | next
        "the next store"       | { String id -> throw new NoClassDefFoundError("example/Store") } | { GraphQLRequest request -> null }
        "the next interceptor" | { String id -> CompletableFuture.completedFuture(HELLO) }        | { GraphQLRequest request -> throw new NoClassDefFoundError("example/Next") }
    }

    void "a request fails when the context of the request cannot be restored after a lookup on another thread"() {
        given:
        CompletableFuture<String> lookup = new CompletableFuture<>()
        def interceptor = interceptor([{ String id -> lookup } as PersistedDocumentStore])
        def element = new FailingContextElement(Thread.currentThread())

        when:
        CompletableFuture<ExecutionResult> result = io.micronaut.core.propagation.PropagatedContext.empty().plus(element).propagate({
            interceptor.intercept(GraphQLRequest.builder("").documentId("hello").build(), chain).toCompletableFuture()
        } as java.util.function.Supplier<CompletableFuture<ExecutionResult>>)
        Thread.start { lookup.complete(HELLO) }
        result.get(1, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause.message == "no context"
        proceeded.isEmpty()
    }

    void "a request is answered, and its document not registered, when its context cannot be restored to check the document"() {
        given:
        def interceptor = interceptor([] as List<PersistedDocumentStore>)
        def extensions = [persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]
        def element = new FailingContextElement(Thread.currentThread())

        when:
        CompletableFuture<ExecutionResult> result = io.micronaut.core.propagation.PropagatedContext.empty().plus(element).propagate({
            interceptor.intercept(GraphQLRequest.builder(HELLO).extensions(extensions).build(), chain).toCompletableFuture()
        } as java.util.function.Supplier<CompletableFuture<ExecutionResult>>)
        Thread.start { execution.complete(ExecutionResult.newExecutionResult().data([hello: "world"]).build()) }

        then:
        result.get(1, TimeUnit.SECONDS).data == [hello: "world"]

        when:
        ExecutionResult byHash = interceptor.intercept(GraphQLRequest.builder("").extensions(extensions).build(), chain).toCompletableFuture().get(1, TimeUnit.SECONDS)

        then:
        byHash.errors*.message == ["PersistedQueryNotFound"]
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

    void "a document longer than the total length of the documents that are kept is rejected when it would be registered"() {
        given:
        def configuration = new PersistedDocumentsConfiguration()
        configuration.automatic.maxWeight = HELLO.length() - 1
        def interceptor = new PersistedDocumentInterceptor([], graphQL(), configuration, new GraphQLExecutionConfiguration())
        def request = GraphQLRequest.builder(HELLO).extensions([persistedQuery: [version: 1, sha256Hash: DocumentIds.sha256(HELLO)]]).build()

        when:
        ExecutionResult result = interceptor.intercept(request, chain).toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.errors[0].message == "The persistedQuery document exceeds the maximum length of 8"
        proceeded.isEmpty()
    }

    void "the total length of the documents that are kept must be positive"() {
        when:
        new PersistedDocumentsConfiguration().automatic.maxWeight = 0

        then:
        thrown(IllegalArgumentException)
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

    void "a store may give a stage that cannot be converted to a CompletableFuture"() {
        given:
        def missing = new UnconvertibleStage<String>()
        def lookup = new UnconvertibleStage<String>()
        def interceptor = interceptor([{ String id -> missing } as PersistedDocumentStore, { String id -> lookup } as PersistedDocumentStore])

        when:
        def result = interceptor.intercept(GraphQLRequest.builder("").documentId("hello").build(), chain).toCompletableFuture()
        missing.complete(null)
        lookup.complete(HELLO)
        execution.complete(ExecutionResult.newExecutionResult().data([hello: "world"]).build())

        then:
        result.get(5, TimeUnit.SECONDS).data == [hello: "world"]
        proceeded*.document == [HELLO]
    }

    void "cancelling a request whose store gives a stage that cannot be converted executes nothing"() {
        given:
        def lookup = new UnconvertibleStage<String>()
        def interceptor = interceptor([{ String id -> lookup } as PersistedDocumentStore])

        when:
        def result = interceptor.intercept(GraphQLRequest.builder("").documentId("hello").build(), chain).toCompletableFuture()
        result.cancel(false)
        lookup.complete(HELLO)

        then:
        result.cancelled
        proceeded.isEmpty()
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

    static final class UnconvertibleStage<T> extends CompletableFuture<T> {
        @Override
        CompletableFuture<T> toCompletableFuture() {
            throw new UnsupportedOperationException("not a CompletableFuture")
        }
    }

    static final class FailingContextElement implements io.micronaut.core.propagation.ThreadPropagatedContextElement<String> {
        final Thread works

        FailingContextElement(Thread works) {
            this.works = works
        }

        @Override
        String updateThreadContext() {
            if (Thread.currentThread() != works) {
                throw new IllegalStateException("no context")
            }
            return null
        }

        @Override
        void restoreThreadContext(String oldState) {
        }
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
