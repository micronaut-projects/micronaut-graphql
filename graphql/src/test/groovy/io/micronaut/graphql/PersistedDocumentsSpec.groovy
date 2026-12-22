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
import graphql.Scalars
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.schema.FieldCoordinates
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLSchema
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.json.JsonMapper
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.http.uri.UriBuilder
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.graphql.persisted.PersistedDocumentStore
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.TempDir
import spock.util.concurrent.PollingConditions

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PersistedDocumentsSpec extends Specification {

    static final String HELLO = "{ hello }"
    static final String BUMP = "mutation { bump }"
    static final AtomicInteger BUMPS = new AtomicInteger()
    static final JsonMapper JSON = JsonMapper.createDefault()

    @TempDir
    Path dir

    @AutoCleanup
    EmbeddedServer embeddedServer

    @AutoCleanup
    HttpClient httpClient

    void "an automatic persisted query is registered by sending it with its hash, then sent by its hash alone"() {
        given:
        start([:])

        when:
        def missing = get([extensions: apq(HELLO)])

        then:
        missing.body.errors[0].message == "PersistedQueryNotFound"
        missing.body.errors[0].extensions.code == "PERSISTED_QUERY_NOT_FOUND"
        !missing.body.containsKey("data")

        when:
        def registered = post([query: HELLO, extensions: apq(HELLO)])
        def found = get([extensions: apq(HELLO)])

        then:
        registered.status == 200
        registered.body.data == [hello: "world"]
        found.status == 200
        found.body == [data: [hello: "world"]]
    }

    void "a document that validates against the schema an instrumentation selects for the request is registered, with the document cache #cache"() {
        given:
        start(["spec.extended-schema": true, "graphql.execution.document-cache.enabled": cache == "on"])
        String extra = "{ extra }"

        when: "the document is sent with its hash, and executes against the schema that has the field"
        def registered = post([query: extra, extensions: apq(extra)])
        def found = get([extensions: apq(extra)])

        then: "it is registered, though the schema of the bean has no such field"
        registered.body.data == [extra: "more"]
        found.status == 200
        found.body == [data: [extra: "more"]]

        where:
        cache << ["on", "off"]
    }

    void "a document whose hash does not match is not executed"() {
        given:
        start([:])

        when:
        def answer = post([query: HELLO, extensions: apq("{ other }")])

        then:
        answer.body.errors[0].message.startsWith("The persistedQuery sha256Hash does not match the document")
        answer.body.errors[0].extensions.classification == "BAD_REQUEST"
        !answer.body.containsKey("data")
    }

    void "a persistedQuery extension without version 1 and a SHA-256 hash is rejected: #extension"() {
        given:
        start([:])

        expect:
        post([query: HELLO, extensions: [persistedQuery: extension]]).body.errors[0].message ==
                "The persistedQuery extension must have version 1 and a SHA-256 sha256Hash"

        where:
        extension << [[version: 2, sha256Hash: sha256(HELLO)], [version: 1.5, sha256Hash: sha256(HELLO)], [version: 1, sha256Hash: "abc"],
                      [version: 1], "x"]
    }

    void "a document that does not validate is not registered"() {
        given:
        start([:])
        String invalid = "{ nope }"

        when:
        def first = post([query: invalid, extensions: apq(invalid)])
        def second = post([extensions: apq(invalid)])

        then:
        first.body.errors[0].extensions.classification == "ValidationError"
        second.body.errors[0].message == "PersistedQueryNotFound"
    }

    void "only the most recently used registered documents are kept"() {
        given:
        start(["graphql.persisted-documents.automatic.max-size": 1])
        String echo = "{ echo(n: 1) }"

        when:
        post([query: HELLO, extensions: apq(HELLO)])
        post([query: echo, extensions: apq(echo)])

        then:
        post([extensions: apq(HELLO)]).body.errors[0].message == "PersistedQueryNotFound"
        post([extensions: apq(echo)]).body.data == [echo: 1]
    }

    void "registered documents are kept up to a total length"() {
        given: "room for two of three documents, which are longer than their number allows for"
        String padded = "{ hello } #" + "x" * 80
        String other = "{ nested { hello } } #" + "x" * 80
        String last = "{ echo(n: 1) } #" + "x" * 80
        start(["graphql.persisted-documents.automatic.max-weight": 250])

        when:
        def answers = [padded, other, last].collect { post([query: it, extensions: apq(it)]) }

        then: "each is executed, and the least recently used one is dropped"
        answers*.status == [200, 200, 200]
        get([extensions: apq(padded)]).body.errors*.message == ["PersistedQueryNotFound"]
        get([extensions: apq(other)]).body.data == [nested: [hello: "world"]]
        get([extensions: apq(last)]).body.data == [echo: 1]
    }

    void "a GET request for a document the server does not have is answered with a response that is not cached: #problem, legacy status codes #legacy"() {
        given:
        start(properties + ["graphql.http.legacy-status-codes": legacy], enabled)
        String accept = legacy ? "application/json" : "application/graphql-response+json"

        when:
        def answer = get(parameters, accept)

        then:
        answer.status == (legacy ? 200 : 422)
        answer.body.errors*.extensions.classification == [classification]
        answer.cacheControl == "no-store"

        and: "no cache stores the response to a POST request without being told to"
        post(parameters, accept).cacheControl == null

        where:
        [problem, enabled, properties, parameters, classification, legacy] << [
                ["a hash", true, [:], [extensions: apq(HELLO)], "PERSISTED_DOCUMENT_NOT_FOUND"],
                ["an identifier", true, [:], [documentId: "nope"], "PERSISTED_DOCUMENT_NOT_FOUND"],
                ["a hash, with registration off", true, ["graphql.persisted-documents.automatic.enabled": false],
                 [extensions: apq(HELLO)], "PERSISTED_DOCUMENT_NOT_SUPPORTED"],
                ["a hash, without persisted documents", false, [:], [extensions: apq(HELLO)], "PERSISTED_DOCUMENT_NOT_SUPPORTED"]
        ].collectMany { [it + true, it + false] }
    }

    void "the response of a GET request that executes a persisted document says nothing about caching"() {
        given:
        start([:])
        post([query: HELLO, extensions: apq(HELLO)])

        when:
        def answer = get([extensions: apq(HELLO)])

        then:
        answer.body.data == [hello: "world"]
        answer.cacheControl == null
    }

    void "a request names a document of the manifest by its identifier: #documentId"() {
        given:
        start(["graphql.persisted-documents.manifests": [manifest([(sha256(HELLO)): HELLO, "echo-v1": "{ echo(n: 2) }"])]])

        expect:
        post([documentId: documentId]).body.data == data
        get([documentId: documentId]).body.data == data

        where:
        documentId                              | data
        "sha256:" + sha256(HELLO)   | [hello: "world"]
        sha256(HELLO).toUpperCase() | [hello: "world"]
        "echo-v1"                               | [echo: 2]
    }

    void "an Apollo persisted query manifest is read"() {
        given:
        String manifest = manifest([format: "apollo-persisted-query-manifest", version: 1, operations: [
                [id: sha256(HELLO), name: "Hello", type: "query", body: HELLO]]])
        start(["graphql.persisted-documents.manifests": [manifest], "graphql.persisted-documents.automatic.enabled": false])

        expect:
        post([extensions: apq(HELLO)]).body.data == [hello: "world"]
    }

    void "an unknown document identifier is an error"() {
        given:
        start([:])

        when:
        def answer = post([documentId: "sha256:" + sha256("{ unknown }")])

        then:
        answer.status == 422
        answer.body.errors[0].extensions.classification == "PERSISTED_DOCUMENT_NOT_FOUND"
        !answer.body.containsKey("data")
    }

    void "a request cannot have both a document and a document identifier"() {
        given:
        start(["graphql.persisted-documents.manifests": [manifest([(sha256(HELLO)): HELLO])]])

        expect:
        post([query: HELLO, documentId: sha256(HELLO)]).body.errors[0].message == "A request cannot have both a query and a documentId"
    }

    void "without persisted documents, a request with both a document and a document identifier is not executed"() {
        given:
        start(["graphql.persisted-documents.enabled": false])
        BUMPS.set(0)

        when:
        def answer = post([query: BUMP, documentId: "bump-v1"])

        then:
        answer.status == 400
        answer.body.errors[0].message == "A request cannot have both a query and a documentId"
        BUMPS.get() == 0
    }

    void "a multipart request with both a document and a document identifier is not executed"() {
        given:
        start(["graphql.persisted-documents.enabled": false, "graphql.http.multipart.enabled": true])
        BUMPS.set(0)

        when:
        def answer = exchange(HttpRequest.POST("/graphql", MultipartBody.builder()
                .addPart("operations", '{"query":"mutation { bump }","documentId":"bump-v1"}').addPart("map", "{}").build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true"))

        then:
        answer.status == 400
        answer.body.errors[0].message == "A request cannot have both a query and a documentId"
        BUMPS.get() == 0
    }

    void "a document is registered only if it parses and validates, whatever answers the request"() {
        given:
        start(["spec.short-circuit": true])
        String invalid = "{ nope }"

        when:
        def first = post([query: invalid, extensions: apq(invalid)])
        def second = post([extensions: apq(invalid)])

        then:
        first.body.data == [cached: true]
        second.body.errors[0].message == "PersistedQueryNotFound"
    }

    void "a request for server-sent events names a persisted document"() {
        given:
        start(["graphql.persisted-documents.manifests": [manifest(["hello-v1": HELLO])]])

        when:
        String events = httpClient.toBlocking().retrieve(HttpRequest.POST("/graphql", [documentId: "hello-v1"])
                .accept(MediaType.TEXT_EVENT_STREAM_TYPE), String)

        then:
        events.contains('event: next\ndata: {"data":{"hello":"world"}}')
        events.contains("event: complete")
    }

    void "a GET request cannot execute a persisted mutation"() {
        given:
        start(["graphql.persisted-documents.manifests": [manifest(["bump-v1": BUMP])]])
        BUMPS.set(0)

        when:
        def answer = get([documentId: "bump-v1"])

        then:
        answer.status == 405
        BUMPS.get() == 0
        post([documentId: "bump-v1"]).body.data == [bump: 1]
    }

    void "when only trusted documents may be executed, a request may send one of them, but no other"() {
        given:
        start(["graphql.persisted-documents.manifests": [manifest([(sha256(HELLO)): HELLO])],
               "graphql.persisted-documents.trusted-only": true])
        String echo = "{ echo(n: 1) }"

        expect:
        post([query: HELLO]).body.data == [hello: "world"]
        post([extensions: apq(HELLO)]).body.data == [hello: "world"]
        post([query: echo]).body.errors[0].extensions.classification == "PERSISTED_DOCUMENT_REQUIRED"
        post([query: echo, extensions: apq(echo)]).body.errors[0].extensions.classification == "PERSISTED_DOCUMENT_REQUIRED"
        post([extensions: apq(echo)]).body.errors[0].message == "PersistedQueryNotSupported"
        post([extensions: apq(echo)]).body.errors[0].extensions.code == "PERSISTED_QUERY_NOT_SUPPORTED"
    }

    void "with registration off, a hash that no store has is not supported, so that an Apollo client stops sending hashes"() {
        given:
        start(["graphql.persisted-documents.manifests"        : [manifest([(sha256(HELLO)): HELLO])],
               "graphql.persisted-documents.automatic.enabled": false])
        String echo = "{ echo(n: 1) }"

        when:
        def unknown = post([extensions: apq(echo)])

        then: "the message and code that Apollo's persisted queries link looks for"
        unknown.body.errors[0].message == "PersistedQueryNotSupported"
        unknown.body.errors[0].extensions.code == "PERSISTED_QUERY_NOT_SUPPORTED"
        unknown.body.errors[0].extensions.classification == "PERSISTED_DOCUMENT_NOT_SUPPORTED"
        !unknown.body.containsKey("data")

        and: "a document the stores have is still found by its hash, and a document sent with its hash executes"
        post([extensions: apq(HELLO)]).body.data == [hello: "world"]
        post([query: echo, extensions: apq(echo)]).body.data == [echo: 1]
    }

    void "trusted-only turns persisted documents on, without enabled"() {
        given:
        start(["graphql.persisted-documents.manifests": [manifest([(sha256(HELLO)): HELLO])], "graphql.persisted-documents.trusted-only": true], false)

        expect:
        post([query: HELLO]).body.data == [hello: "world"]
        post([query: "{ echo(n: 1) }"]).body.errors[0].extensions.classification == "PERSISTED_DOCUMENT_REQUIRED"
    }

    void "the application does not start when trusted-only is true and persisted documents are turned off"() {
        when:
        start(["graphql.persisted-documents.enabled": false, "graphql.persisted-documents.trusted-only": true])

        then:
        def e = thrown(Exception)
        messages(e).contains("graphql.persisted-documents.trusted-only is true, which requires persisted documents, but graphql.persisted-documents.enabled is false")
    }

    void "without persisted documents, a request that names one is told they are not supported"() {
        given:
        start(["graphql.persisted-documents.enabled": false])

        when:
        def apqAnswer = post([extensions: apq(HELLO)])
        def idAnswer = post([documentId: "hello"])

        then:
        apqAnswer.body.errors[0].message == "PersistedQueryNotSupported"
        apqAnswer.body.errors[0].extensions.code == "PERSISTED_QUERY_NOT_SUPPORTED"
        idAnswer.body.errors[0].message == "Persisted documents are not supported"
        post([query: HELLO]).body.data == [hello: "world"]
    }

    void "the application does not start with a manifest that is not valid: #problem"() {
        when:
        start(["graphql.persisted-documents.manifests": [manifest(documents)]])

        then:
        def e = thrown(Exception)
        messages(e).contains(message)

        where:
        problem               | documents                              | message
        "a wrong digest"      | [(sha256("{ x }")): HELLO] | "is not the document its identifier is the digest of"
        "an invalid document" | ["broken": "{ nope }"]                 | "Persisted documents do not validate against the schema: broken:"
        "a non-string"        | ["broken": 1]                          | "must give each document as a string"
    }

    void "manifest documents are validated at startup with the configured token limit: #maxTokens"() {
        given: "a document of more tokens than the parser allows by default"
        String large = "{ " + "hello " * 16_000 + "}"
        Map<String, Object> properties = [
                "graphql.persisted-documents.manifests": [manifest(["large": large, "hello": HELLO])],
                "graphql.execution.limits.max-complexity": 20_000
        ]
        if (maxTokens != null) {
            properties["graphql.execution.limits.max-tokens"] = maxTokens
        }

        when:
        Exception failure = null
        try {
            start(properties)
        } catch (Exception e) {
            failure = e
        }

        then:
        (failure == null) == starts
        !starts || post([documentId: "large"]).body.data == [hello: "world"]
        starts || (messages(failure).contains("Persisted documents do not validate against the schema:") && messages(failure).contains(invalid + ":"))

        where:
        maxTokens | starts | invalid
        null      | false  | "large"
        20_000    | true   | null
        0         | true   | null
        2         | false  | "hello"
    }

    void "with no token limit, a document of more tokens than the parser allows by default is registered, then sent by its hash alone"() {
        given:
        String large = "{ " + "hello " * 16_000 + "}"
        start(["graphql.execution.limits.max-tokens"                     : 0,
               "graphql.execution.limits.max-complexity"                 : 20_000,
               "graphql.persisted-documents.automatic.max-document-length": 200_000])

        when:
        def registered = post([query: large, extensions: apq(large)])
        def found = post([extensions: apq(large)])

        then:
        registered.body.data == [hello: "world"]
        found.status == 200
        found.body == [data: [hello: "world"]]
    }

    void "a manifest document that validates is still held to the #limit limit when it executes"() {
        given: "a document that validates against the schema, so that the application starts"
        start(["graphql.persisted-documents.manifests": [manifest([(sha256(document)): document, "hello": HELLO])],
               ("graphql.execution.limits." + limit)  : 1])

        when:
        def byId = post([documentId: "sha256:" + sha256(document)])
        def byHash = post([extensions: apq(document)])

        then:
        byId.body == byHash.body
        byId.status == 422
        byHash.status == 422
        !byId.body.containsKey("data")
        byId.body.errors*.message == [message]
        post([documentId: "hello"]).body.data == [hello: "world"]

        where:
        limit            | document                 | message
        "max-depth"      | "{ nested { hello } }"   | "maximum query depth exceeded 2 > 1"
        "max-complexity" | "{ hello echo(n: 1) }"   | "maximum query complexity exceeded 2 > 1"
    }

    void "a store lookup that runs past graphql.execution.timeout is answered with 503, and cancelled"() {
        given:
        HangingStore.LOOKUPS.clear()
        start(["spec.hanging-store": true, "graphql.execution.timeout": "200ms"])

        when:
        def answer = post([documentId: "hanging"])

        then:
        answer.status == 503
        answer.body.errors*.extensions.classification == ["TIMEOUT"]
        !answer.body.containsKey("data")
        HangingStore.LOOKUPS.size() == 1

        and: "the lookup is cancelled as the request completes, which may be after the answer reached the client"
        new PollingConditions(timeout: 5).eventually {
            assert HangingStore.LOOKUPS[0].isCancelled()
        }
    }

    void "a store lookup and the execution of its document share the deadline of graphql.execution.timeout"() {
        given: "a lookup of 300 ms, a field of 400 ms, and a timeout of 500 ms"
        start(["spec.slow-store": true, "graphql.execution.timeout": "500ms"])

        when: "the lookup and the execution together run past the timeout, though each is within it"
        def late = post([documentId: "slow"])

        then:
        late.status == 503
        late.body.errors*.extensions.classification == ["TIMEOUT"]

        when: "the lookup and an execution that takes little time"
        def early = post([documentId: "hello"])

        then:
        early.status == 200
        early.body.data == [hello: "world"]
    }

    void "a configured manifest must exist"() {
        when:
        start(["graphql.persisted-documents.manifests": ["file:" + dir.resolve("missing.json")]])

        then:
        def e = thrown(Exception)
        messages(e).contains("missing.json does not exist")
    }

    void "manifest documents are not validated when validation is off"() {
        when:
        start(["graphql.persisted-documents.manifests": [manifest(["broken": "{ nope }"])], "graphql.persisted-documents.validate": false])

        then:
        post([documentId: "broken"]).body.errors[0].extensions.classification == "ValidationError"
    }

    private static String sha256(String document) {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(document.getBytes(StandardCharsets.UTF_8)))
    }

    private static Map apq(String document) {
        return [persistedQuery: [version: 1, sha256Hash: sha256(document)]]
    }

    private String manifest(Map documents) {
        Path file = Files.createTempFile(dir, "manifest", ".json")
        Files.writeString(file, JSON.writeValueAsString(documents))
        return "file:" + file
    }

    private static String messages(Throwable e) {
        StringBuilder messages = new StringBuilder()
        for (Throwable cause = e; cause != null; cause = cause.cause == cause ? null : cause.cause) {
            messages.append(cause.message).append('\n')
        }
        return messages.toString()
    }

    private void start(Map<String, Object> properties, boolean enabled = true) {
        Map<String, Object> configuration = ["spec.name": PersistedDocumentsSpec.simpleName] as Map<String, Object>
        if (enabled) {
            configuration["graphql.persisted-documents.enabled"] = true
        }
        configuration.putAll(properties)
        embeddedServer = ApplicationContext.run(EmbeddedServer, configuration)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)
    }

    private Answer get(Map<String, Object> parameters, String accept = "application/graphql-response+json") {
        UriBuilder uri = UriBuilder.of("/graphql")
        parameters.each { name, value -> uri.queryParam(name, value instanceof String ? value : JSON.writeValueAsString(value)) }
        return exchange(HttpRequest.GET(uri.toString()), accept)
    }

    private Answer post(Map<String, Object> body, String accept = "application/graphql-response+json") {
        return exchange(HttpRequest.POST("/graphql", body), accept)
    }

    private Answer exchange(MutableHttpRequest<?> request, String accept = "application/graphql-response+json") {
        request.header("Accept", accept)
        HttpResponse<Map> response
        try {
            response = httpClient.toBlocking().exchange(request, Map)
        } catch (HttpClientResponseException e) {
            return new Answer(status: e.status.code, body: e.response.getBody(Map).orElse(null),
                    cacheControl: e.response.header("Cache-Control"))
        }
        return new Answer(status: response.status.code, body: response.body(), cacheControl: response.header("Cache-Control"))
    }

    static class Answer {
        int status
        Map body
        String cacheControl
    }

    @Factory
    @Requires(property = "spec.name", value = "PersistedDocumentsSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL(@Value('${spec.extended-schema:false}') boolean extended) {
            def registry = new SchemaParser().parse("""
                type Query { hello: String echo(n: Int!): Int nested: Query slow: String }
                type Mutation { bump: Int }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            .dataFetcher("echo", { it.getArgument("n") } as DataFetcher)
                            .dataFetcher("nested", { [:] } as DataFetcher)
                            .dataFetcher("slow", { CompletableFuture.supplyAsync({ "late" },
                                    CompletableFuture.delayedExecutor(400, TimeUnit.MILLISECONDS)) } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation").dataFetcher("bump", { BUMPS.incrementAndGet() } as DataFetcher))
                    .build()
            def schema = new SchemaGenerator().makeExecutableSchema(registry, wiring)
            def builder = GraphQL.newGraphQL(schema)
            if (extended) {
                // each request executes against a schema with a field that the schema of the bean does not have
                def wider = schema.transform(b -> b.query(schema.queryType.transform(q -> q.field(
                        GraphQLFieldDefinition.newFieldDefinition().name("extra").type(Scalars.GraphQLString)))))
                        .transform(b -> b.codeRegistry(schema.codeRegistry.transform(c -> c.dataFetcher(
                                FieldCoordinates.coordinates("Query", "extra"), { "more" } as DataFetcher))))
                builder.instrumentation(new SimplePerformantInstrumentation() {
                    @Override
                    GraphQLSchema instrumentSchema(GraphQLSchema original, InstrumentationExecutionParameters parameters,
                                                   InstrumentationState state) {
                        return wider
                    }
                })
            }
            return builder.build()
        }
    }

    /**
     * A store, such as a remote cache, whose lookup of the document "hanging" never completes.
     */
    @Singleton
    @Requires(property = "spec.name", value = "PersistedDocumentsSpec")
    @Requires(property = "spec.hanging-store")
    static class HangingStore implements PersistedDocumentStore {
        static final List<CompletableFuture<String>> LOOKUPS = new CopyOnWriteArrayList<>()

        @Override
        CompletionStage<String> find(String id) {
            if (id != "hanging") {
                return CompletableFuture.completedFuture(null)
            }
            CompletableFuture<String> lookup = new CompletableFuture<>()
            LOOKUPS << lookup
            return lookup
        }
    }

    /**
     * A store whose lookups take 300 ms.
     */
    @Singleton
    @Requires(property = "spec.name", value = "PersistedDocumentsSpec")
    @Requires(property = "spec.slow-store")
    static class SlowStore implements PersistedDocumentStore {
        @Override
        CompletionStage<String> find(String id) {
            String document = [slow: "{ slow }", hello: HELLO][id]
            return CompletableFuture.supplyAsync({ document }, CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS))
        }
    }

    /**
     * Answers each request itself, before GraphQL Java parses the document, as a cache might.
     */
    @Singleton
    @Requires(property = "spec.name", value = "PersistedDocumentsSpec")
    @Requires(property = "spec.short-circuit")
    static class CachingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([cached: true]).build())
        }
    }
}
