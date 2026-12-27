package io.micronaut.graphql

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLError
import graphql.GraphqlErrorBuilder
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.core.type.Argument
import io.micronaut.json.JsonMapper
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpRequestWrapper
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import org.jspecify.annotations.Nullable
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.http.uri.UriBuilder
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.nio.charset.StandardCharsets
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Checks the endpoint against the GraphQL over HTTP specification draft, with a real schema.
 */
class GraphQLOverHttpSpec extends Specification {

    static final String GRAPHQL_RESPONSE = GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON
    static final AtomicInteger EXECUTIONS = new AtomicInteger()
    static final AtomicReference<CountDownLatch> BLOCKED_RELEASE = new AtomicReference<>(new CountDownLatch(0))
    static final AtomicBoolean BLOCKED_RETURNED = new AtomicBoolean()
    static final AtomicReference<CountDownLatch> HANG_STARTED = new AtomicReference<>(new CountDownLatch(0))
    static final AtomicReference<CountDownLatch> WATCHED_CANCELLED = new AtomicReference<>(new CountDownLatch(0))

    @AutoCleanup
    EmbeddedServer embeddedServer

    @AutoCleanup
    HttpClient httpClient

    def setup() {
        start([:])
        EXECUTIONS.set(0)
    }

    void "a query over GET answers 200 with the GraphQL response media type in UTF-8"() {
        when:
        Answer answer = get([query: "{ hello }"])

        then:
        answer.status == 200
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.body == [data: [hello: "world"]]
    }

    void "a client that prefers application/json gets it on success"() {
        when:
        Answer answer = get([query: "{ hello }"], "application/json")

        then:
        answer.status == 200
        answer.contentType == "application/json;charset=utf-8"
        answer.body.data == [hello: "world"]
    }

    void "the media type the client prefers wins: #accept"() {
        expect:
        get([query: "{ hello }"], accept).contentType.startsWith(expected)

        where:
        accept                                                                | expected
        "application/json;q=0.9, ${GRAPHQL_RESPONSE}"                         | GRAPHQL_RESPONSE
        "application/json, ${GRAPHQL_RESPONSE};q=0.5"                         | "application/json"
        "application/*"                                                       | GRAPHQL_RESPONSE
        "*/*"                                                                 | GRAPHQL_RESPONSE
        "text/html, application/xhtml+xml, application/xml;q=0.9, */*;q=0.8" | GRAPHQL_RESPONSE
        "application/json, */*;q=0.1"                                         | "application/json"
        // a range with parameters matches only a response that has them, and every response is UTF-8
        "${GRAPHQL_RESPONSE};charset=iso-8859-1, application/json;q=0.5"      | "application/json"
        "${GRAPHQL_RESPONSE};charset=UTF-8, application/json;q=0.5"           | GRAPHQL_RESPONSE
        "${GRAPHQL_RESPONSE};charset=\"utf-8\", application/json;q=0.5"       | GRAPHQL_RESPONSE
        "${GRAPHQL_RESPONSE};version=2, application/json;q=0.5"               | "application/json"
        "${GRAPHQL_RESPONSE};charset=utf-8;q=0.1, ${GRAPHQL_RESPONSE}, application/json;q=0.5" | "application/json"
        // the parameters of a wildcard rank it above the same wildcard without them, but not above a name
        "application/*;charset=utf-8;q=0.1, application/*, application/json;q=0.5" | "application/json"
        "*/*;charset=utf-8;q=0.1, */*, application/json;q=0.5"                | "application/json"
        "application/*;charset=utf-8, application/json;q=0.5, ${GRAPHQL_RESPONSE};q=0.1" | "application/json"
        "*/*;charset=utf-8;q=0, application/*"                                | GRAPHQL_RESPONSE
    }

    void "a client that accepts neither media type gets 406: #accept"() {
        when:
        Answer answer = get([query: "{ hello }"], accept)

        then:
        answer.status == 406
        answer.body.errors[0].message.contains(GRAPHQL_RESPONSE)
        EXECUTIONS.get() == 0

        where:
        accept << [
                "text/html",
                // every response is UTF-8, which the more specific range excludes, in either order
                "application/*;charset=utf-8;q=0, application/*;q=1",
                "application/*;q=1, application/*;charset=utf-8;q=0",
                "*/*;charset=utf-8;q=0, */*;q=1",
        ]
    }

    void "a document that does not parse gets 400 and is not executed"() {
        when:
        Answer answer = post([query: "{ hello"])

        then:
        answer.status == 400
        answer.contentType.startsWith(GRAPHQL_RESPONSE)
        !answer.body.containsKey("data")
        answer.body.errors[0].message.contains("Invalid syntax")
        EXECUTIONS.get() == 0
    }

    void "an error status keeps the GraphQL response media type for a client that prefers application/json"() {
        when:
        Answer answer = post([query: "{ hello"], "application/json")

        then:
        answer.status == 400
        answer.contentType.startsWith(GRAPHQL_RESPONSE)
    }

    void "a document that fails validation gets 422 and is not executed"() {
        when:
        Answer answer = post([query: "{ nope }"])

        then:
        answer.status == 422
        !answer.body.containsKey("data")
        answer.body.errors[0].extensions.classification == "ValidationError"
        EXECUTIONS.get() == 0
    }

    void "an operation that cannot be determined gets 422"() {
        expect:
        post([query: "query a { hello } query b { hello }"]).status == 422
        post([query: "query a { hello }", operationName: "b"]).status == 422
    }

    void "variables that cannot be coerced get 422"() {
        when:
        Answer answer = post([query: 'query ($n: Int!) { echo(n: $n) }', variables: [n: "not a number"]])

        then:
        answer.status == 422
        EXECUTIONS.get() == 0
    }

    void "a request with a missing or wrong-typed parameter gets 422: #body"() {
        when:
        Answer answer = post(body)

        then:
        answer.status == 422
        answer.contentType.startsWith(GRAPHQL_RESPONSE)
        answer.body.errors[0].message.contains(message)

        where:
        body                                                  | message
        [:]                                                   | "query parameter is required"
        [query: 1]                                            | "query parameter must be a string"
        [query: "{ hello }", operationName: 1]                | "operationName parameter must be a string"
        [query: "{ hello }", variables: "x"]                  | "variables parameter must be a JSON object"
        [query: "{ hello }", extensions: [1]]                 | "extensions parameter must be a JSON object"
    }

    void "a GET without a query gets 422"() {
        expect:
        get([:]).status == 422
    }

    void "a body that is not JSON gets 400"() {
        when:
        Answer answer = send(HttpRequest.POST("/graphql", "{ not json").contentType(MediaType.APPLICATION_JSON_TYPE))

        then:
        answer.status == 400
        answer.body.errors[0].message.contains("Invalid JSON")
    }

    void "empty optional GET parameters are treated as omitted"() {
        when:
        Answer answer = get([query: "{ hello }", operationName: "", variables: "", extensions: ""])

        then:
        answer.status == 200
        answer.body.data == [hello: "world"]
    }

    void "a GET mutation gets 405 with an Allow header and is not executed"() {
        when:
        Answer answer = get([query: "mutation { bump }"])

        then:
        answer.status == 405
        answer.headers.get(HttpHeaders.ALLOW) == "POST"
        answer.body.errors[0].extensions.classification == "OPERATION_NOT_ALLOWED"
        EXECUTIONS.get() == 0
    }

    void "a GET may select the query of a document that also has a mutation"() {
        expect:
        get([query: "query read { hello } mutation write { bump }", operationName: "read"]).body.data == [hello: "world"]
        get([query: "query read { hello } mutation write { bump }", operationName: "write"]).status == 405
        EXECUTIONS.get() == 1
    }

    void "a POST mutation executes"() {
        expect:
        post([query: "mutation { bump }"]).body.data == [bump: 1]
    }

    void "a POST subscription is refused, since it needs a streaming transport"() {
        when:
        Answer answer = post([query: "subscription { ticks }"])

        then:
        answer.status == 422
        answer.body.errors[0].message.contains("subscription")
    }

    void "partial success answers 200 by default with data and errors"() {
        when:
        Answer answer = post([query: "{ hello failing }"])

        then:
        answer.status == 200
        answer.body.data == [hello: "world", failing: null]
        answer.body.errors.size() == 1
    }

    void "partial success can answer 294 as the draft recommends"() {
        given:
        start(["graphql.http.partial-success-status": 294])

        when:
        Answer answer = post([query: "{ hello failing }"])

        then:
        answer.status == 294
        answer.body.data.hello == "world"
    }

    void "the partial success status must allow a body: #status"() {
        when:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLOverHttpSpec.simpleName,
                "graphql.http.partial-success-status": status])
        context.getBean(GraphQLHttpConfiguration)

        then:
        Exception e = thrown()
        rootCause(e).message.contains("must allow a response body")

        where:
        status << [204, 205]
    }

    void "the status of #property must allow a body: #status"() {
        when:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLOverHttpSpec.simpleName,
                ("graphql.http." + property): status])
        context.getBean(GraphQLHttpConfiguration)

        then:
        Exception e = thrown()
        rootCause(e).message.contains("must allow a response body")

        where:
        [property, status] << [["execution-timeout-status", "execution-rejected-status"], [204, 205, 304]].combinations()
    }

    void "a response declares that it varies by Accept, keeping other Vary values"() {
        when:
        Answer graphql = get([query: "{ hello }"])
        Answer json = get([query: "{ hello }"], "application/json")
        Answer error = get([query: "{"], "application/json")

        then:
        graphql.contentType.startsWith(GRAPHQL_RESPONSE)
        json.contentType.startsWith("application/json")
        [graphql, json, error].every { it.headers.get(HttpHeaders.VARY) == HttpHeaders.ACCEPT }

        when:
        Answer withOrigin = send(HttpRequest.GET(UriBuilder.of("/graphql").queryParam("query", "{ hello }").build())
                .header("X-Vary", "Origin"))

        then:
        withOrigin.allHeaders.get(HttpHeaders.VARY).collectMany { it.split(",")*.trim() } as Set == ["Origin", "Accept"] as Set
    }

    void "the partial success status must be a 2xx status"() {
        when:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLOverHttpSpec.simpleName,
                "graphql.http.partial-success-status": 500])
        context.getBean(GraphQLHttpConfiguration)

        then:
        Exception e = thrown()
        rootCause(e).message.contains("2xx")
    }

    void "legacy status codes answer application/json requests with 200"() {
        given:
        start(["graphql.http.legacy-status-codes": true])

        expect:
        post([query: "{ nope }"], "application/json").status == 200
        post([query: "{ nope }"]).status == 200
        post([query: "{ nope }"], GRAPHQL_RESPONSE).status == 422
    }

    void "legacy status codes keep 405 for a GET mutation"() {
        given:
        start(["graphql.http.legacy-status-codes": true])

        when:
        Answer answer = get([query: "mutation { bump }"], "application/json")

        then:
        answer.status == 405
        answer.headers.get(HttpHeaders.ALLOW) == "POST"
        EXECUTIONS.get() == 0
    }

    void "the message of an exception thrown by a data fetcher is hidden"() {
        when:
        Answer answer = post([query: "{ failing }"])

        then:
        answer.body.errors[0].message == "Internal server error"
        answer.body.errors[0].path == ["failing"]
        answer.body.errors[0].extensions.classification == "INTERNAL_ERROR"
    }

    void "the message of a listed exception type is shown"() {
        given:
        start(["graphql.execution.errors.show-messages-for": [IllegalStateException.name]])

        expect:
        post([query: "{ failing }"]).body.errors[0].message == "secret detail"
    }

    void "a hidden exception type wins over a shown one"() {
        given:
        start(["graphql.execution.errors.show-messages-for": [RuntimeException.name],
               "graphql.execution.errors.hide-messages-for": [IllegalStateException.name]])

        expect:
        post([query: "{ failing }"]).body.errors[0].message == "Internal server error"
    }

    void "an exception that is a GraphQL error is reported as it is"() {
        expect:
        post([query: "{ notFound }"]).body.errors[0].message == "No such thing"
        post([query: "{ notFound }"]).body.errors[0].path == ["notFound"]
    }

    void "an exception resolver turns an exception into the reported error"() {
        when:
        Answer answer = post([query: "{ resolved }"])

        then:
        answer.body.errors[0].message == "Resolved: boom"
        answer.body.errors[0].path == ["resolved"]
    }

    void "a POST body that a filter replaced is the request that runs: #description"() {
        when: "a filter replaces the document of the request with another one"
        MutableHttpRequest<?> request = HttpRequest.POST("/graphql", [query: "{ hello }"])
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .header("X-Replace-Body", kind)
        Answer answer = send(request)

        then:
        answer.status == 200
        answer.body == [data: [echo: 7]]

        where:
        description     | kind
        "a String"      | "string"
        "bytes"         | "bytes"
        "a Map"         | "map"
    }

    void "a POST that a filter continues with a wrapper of the request runs the body received"() {
        when: "a filter wraps the request, as one that overrides a header does, and sets no body"
        MutableHttpRequest<?> request = HttpRequest.POST("/graphql", [query: "{ echo(n: 3) }"])
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .header("X-Replace-Body", "wrapped")
        Answer answer = send(request)

        then:
        answer.status == 200
        answer.body == [data: [echo: 3]]
    }

    void "an operation that runs longer than the timeout is cancelled"() {
        given:
        start(["graphql.execution.timeout": "200ms"])

        when:
        Answer answer = post([query: "{ slow }"])

        then:
        answer.status == 503
        answer.body.errors[0].extensions.classification == "TIMEOUT"
    }

    void "a synchronous data fetcher that runs longer than the timeout times out"() {
        given:
        start(["graphql.execution.timeout": "200ms"])

        when:
        Answer answer = post([query: "{ slowSync }"])

        then:
        answer.status == 503
        answer.body.errors[0].extensions.classification == "TIMEOUT"
    }

    void "the timeout answers while a synchronous data fetcher is still running"() {
        given:
        start(["graphql.execution.timeout": "200ms"])
        BLOCKED_RELEASE.set(new CountDownLatch(1))
        BLOCKED_RETURNED.set(false)

        when:
        Answer answer = post([query: "{ blockedSync }"])

        then: "the answer did not wait for the fetcher"
        answer.status == 503
        answer.body.errors[0].extensions.classification == "TIMEOUT"
        !BLOCKED_RETURNED.get()

        cleanup:
        BLOCKED_RELEASE.get().countDown()
    }

    void "a client that disconnects before the answer cancels the operation: #description"() {
        given:
        start(["graphql.http.batching.enabled": true])
        HANG_STARTED.set(new CountDownLatch(1))
        WATCHED_CANCELLED.set(new CountDownLatch(1))
        String operation = '{"query":"{ hang }","extensions":{"watch":true}}'
        byte[] bytes = (batch ? "[" + operation + "]" : operation).getBytes(StandardCharsets.UTF_8)
        Logger routes = (Logger) LoggerFactory.getLogger("io.micronaut.http.server.RouteExecutor")
        Level level = routes.level
        routes.level = Level.DEBUG
        ListAppender<ILoggingEvent> logged = new ListAppender<>()
        logged.start()
        routes.addAppender(logged)

        when: "the client sends a request, and closes the connection while the operation runs"
        Socket socket = new Socket("localhost", embeddedServer.port)
        socket.outputStream.write(("POST /graphql HTTP/1.1\r\nHost: localhost\r\n"
                + "Content-Type: application/json\r\nAccept: ${accept}\r\n"
                + "Content-Length: ${bytes.length}\r\n\r\n").getBytes(StandardCharsets.US_ASCII))
        socket.outputStream.write(bytes)
        socket.outputStream.flush()
        boolean started = HANG_STARTED.get().await(10, TimeUnit.SECONDS)
        socket.close()

        then: "the operation is cancelled"
        started
        WATCHED_CANCELLED.get().await(10, TimeUnit.SECONDS)

        and: "the route ends as one whose client went away, which is not an error of the application"
        new PollingConditions(timeout: 10).eventually {
            // a copy: the event loop appends to the list
            assert new ArrayList<>(logged.list).any { it.formattedMessage.contains("client connectivity") }
        }
        !new ArrayList<>(logged.list).any { it.level == Level.ERROR }

        cleanup:
        routes.detachAppender(logged)
        routes.level = level

        where:
        description | accept              | batch
        "JSON"      | "application/json"  | false
        "a batch"   | "application/json"  | true
        "SSE"       | "text/event-stream" | false
    }

    void "a document deeper than the limit is not executed"() {
        given:
        start(["graphql.execution.limits.max-depth": 2])

        expect:
        post([query: "{ node { child { child { name } } } }"]).status == 422
        post([query: "{ node { name } }"]).status == 200
    }

    void "a document more complex than the limit is not executed"() {
        given:
        start(["graphql.execution.limits.max-complexity": 2])

        expect:
        post([query: "{ hello echo(n: 1) node { name } }"]).status == 422
        post([query: "{ hello }"]).status == 200
    }

    void "a document with more tokens than the limit does not parse"() {
        given:
        start(["graphql.execution.limits.max-tokens": 5])

        expect:
        post([query: "{ hello hello hello hello hello hello }"]).status == 400
    }

    void "parsed documents are cached"() {
        given:
        GraphQL graphQL = embeddedServer.applicationContext.getBean(GraphQL)

        when:
        post([query: "{ hello }"])
        post([query: "{ hello }"])
        post([query: "{ nope }"])

        then: "the valid document is cached once and the invalid one not at all"
        graphQL.preparsedDocumentProvider instanceof CachingPreparsedDocumentProvider
        (graphQL.preparsedDocumentProvider as CachingPreparsedDocumentProvider).size() == 1
    }

    void "the document cache can be disabled"() {
        given:
        start(["graphql.execution.document-cache.enabled": false])

        expect:
        !(embeddedServer.applicationContext.getBean(GraphQL).preparsedDocumentProvider instanceof CachingPreparsedDocumentProvider)
    }

    void "the limits are chained after the operation guard"() {
        given:
        start(["graphql.execution.limits.max-depth": 5])

        expect:
        embeddedServer.applicationContext.getBean(GraphQL).instrumentation instanceof ChainedInstrumentation
    }

    void "interceptors see the extensions and can add to the GraphQL context"() {
        when:
        Answer answer = post([query: "{ tenant }", extensions: [tenant: "acme"]])

        then:
        answer.body.data == [tenant: "acme"]
    }

    void "GET extensions are decoded from JSON"() {
        expect:
        get([query: "{ tenant }", extensions: '{"tenant":"acme"}']).body.data == [tenant: "acme"]
    }

    void "an interceptor can refuse a request with an HTTP status"() {
        when:
        Answer answer = send(HttpRequest.POST("/graphql", [query: "{ hello }"]).header("X-Deny", "true"))

        then: "the headers the interceptor set are kept"
        answer.status == 401
        answer.headers.get(HttpHeaders.WWW_AUTHENTICATE) == "Bearer"
        answer.body.errors[0].message == "Denied"
        EXECUTIONS.get() == 0
    }

    void "an interceptor can short-circuit with its own result and set response headers"() {
        when:
        Answer answer = send(HttpRequest.POST("/graphql", [query: "{ hello }"]).header("X-Cached", "true"))

        then:
        answer.status == 200
        answer.body.data == [hello: "cached"]
        answer.headers.get("X-Cache") == "hit"
        EXECUTIONS.get() == 0
    }

    void "the request locale is passed to GraphQL Java"() {
        expect:
        send(HttpRequest.POST("/graphql", [query: "{ locale }"]).header(HttpHeaders.ACCEPT_LANGUAGE, "fr-CA")).body.data == [locale: "fr-CA"]
    }

    void "batching, multipart and application/graphql requests are off by default"() {
        expect:
        send(HttpRequest.POST("/graphql", '[{"query":"{ hello }"}]').contentType(MediaType.APPLICATION_JSON_TYPE)).status == 400
        send(HttpRequest.POST("/graphql", "{ hello }").contentType(MediaType.APPLICATION_GRAPHQL_TYPE)).status == 415
        send(HttpRequest.POST(UriBuilder.of("/graphql").queryParam("query", "{ hello }").build(), "")
                .contentType(MediaType.APPLICATION_GRAPHQL_TYPE)).status == 415
        send(HttpRequest.POST("/graphql", io.micronaut.http.client.multipart.MultipartBody.builder()
                .addPart("operations", '{"query":"{ hello }"}').addPart("map", "{}").build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")).status == 415
        EXECUTIONS.get() == 0
    }

    void "application/graphql requests can be turned on"() {
        given:
        start(["graphql.http.legacy-content-types": true])

        expect:
        send(HttpRequest.POST("/graphql", "{ hello }").contentType(MediaType.APPLICATION_GRAPHQL_TYPE)).body.data == [hello: "world"]
    }

    void "an application/graphql document is read in the charset of its content type, #contentType, or else UTF-8, whatever Accept-Charset says"() {
        given:
        start(["graphql.http.legacy-content-types": true])

        expect:
        send(HttpRequest.POST("/graphql", '{ text(value: "caf\u00e9") }'.getBytes(charset))
                .contentType(contentType)
                .header(HttpHeaders.ACCEPT_CHARSET, "iso-8859-1")).body.data == [text: "caf\u00e9"]

        where:
        contentType                                  | charset
        "application/graphql"                        | "UTF-8"
        "application/graphql;charset=utf-8"          | "UTF-8"
        "application/graphql;charset=iso-8859-1"     | "ISO-8859-1"
        "application/graphql;charset=no-such-thing"  | "UTF-8"
    }

    void "a batch answers each operation in order, with request errors in place"() {
        given:
        start(["graphql.http.batching.enabled": true])

        when:
        Answer answer = send(HttpRequest.POST("/graphql", '[{"query":"{ hello }"}, {"query": 1}, 3, {"query":"mutation { bump }"}]')
                .contentType(MediaType.APPLICATION_JSON_TYPE))

        then:
        answer.status == 200
        answer.body[0] == [data: [hello: "world"]]
        answer.body[1].errors[0].message.contains("must be a string")
        answer.body[2].errors[0].message.contains("must be a JSON object")
        answer.body[3] == [data: [bump: 1]]
    }

    void "an operation of a batch that an interceptor refuses gets an error in its place, and the others still run"() {
        given:
        start(["graphql.http.batching.enabled": true])

        when:
        Answer answer = send(HttpRequest.POST("/graphql", '[{"query":"mutation { bump }"}, '
                + '{"query":"{ hello }","extensions":{"deny":"refused"}}, '
                + '{"query":"{ hello }","extensions":{"deny":"failed"}}, '
                + '{"query":"mutation { bump }"}]')
                .contentType(MediaType.APPLICATION_JSON_TYPE))

        then: "the results keep their places, and the refusal and the failure do not stop the batch"
        answer.status == 200
        answer.body.size() == 4
        answer.body[0] == [data: [bump: 1]]
        answer.body[1] == [errors: [[message: "Refused"]]]
        answer.body[2] == [errors: [[message: "Internal server error"]]]
        answer.body[3] == [data: [bump: 2]]
    }

    void "BAD_REQUEST error type maps to HTTP 400"() {
        when:
        Answer answer = send(HttpRequest.POST("/graphql", [query: "{ hello }"]).header("X-Bad-Request", "true"))

        then:
        answer.status == 400
        answer.body.errors[0].extensions.classification == "BAD_REQUEST"
    }

    void "multipart request executes off the Netty event loop and rejects duplicate parts"() {
        given:
        start(["graphql.http.multipart.enabled": true])

        when:
        Answer ok = send(HttpRequest.POST("/graphql", io.micronaut.http.client.multipart.MultipartBody.builder()
                .addPart("operations", '{"query":"{ threadName }"}')
                .addPart("map", "{}")
                .build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true"))

        then:
        ok.status == 200
        !ok.body.data.threadName.toString().contains("EventLoop")

        when:
        Answer dup = send(HttpRequest.POST("/graphql", io.micronaut.http.client.multipart.MultipartBody.builder()
                .addPart("operations", '{"query":"{ hello }"}')
                .addPart("operations", '{"query":"{ hello }"}')
                .addPart("map", "{}")
                .build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true"))

        then:
        dup.status == 400
    }

    private Answer get(Map<String, Object> parameters, String accept = null) {
        UriBuilder uri = UriBuilder.of("/graphql")
        parameters.each { k, v -> uri.queryParam(k, v) }
        MutableHttpRequest<?> request = HttpRequest.GET(uri.build())
        return send(accept == null ? request : request.accept(accept))
    }

    private Answer post(Map<String, Object> body, String accept = null) {
        MutableHttpRequest<?> request = HttpRequest.POST("/graphql", body).contentType(MediaType.APPLICATION_JSON_TYPE)
        return send(accept == null ? request : request.accept(accept))
    }

    private Answer send(MutableHttpRequest<?> request) {
        HttpResponse<String> response
        try {
            response = httpClient.toBlocking().exchange(request, String)
        } catch (HttpClientResponseException e) {
            response = e.response as HttpResponse<String>
        }
        String body = response.getBody(String).orElse(null)
        return new Answer(status: response.code(),
                contentType: response.headers.get(HttpHeaders.CONTENT_TYPE),
                headers: response.headers.asMap().collectEntries { k, v -> [k, v[0]] },
                allHeaders: response.headers.asMap(),
                body: body ? embeddedServer.applicationContext.getBean(JsonMapper).readValue(body, Argument.OBJECT_ARGUMENT) : null)
    }

    private void start(Map<String, Object> properties) {
        httpClient?.close()
        embeddedServer?.close()
        embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": GraphQLOverHttpSpec.simpleName] + properties)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e
        while (cause.cause != null && cause.cause != cause) {
            cause = cause.cause
        }
        return cause
    }

    static class Answer {
        int status
        String contentType
        Map<String, String> headers
        Map<String, List<String>> allHeaders
        def body
    }

    static class NotFoundException extends RuntimeException implements GraphQLError {
        NotFoundException() {
            super("No such thing")
        }

        @Override
        List<graphql.language.SourceLocation> getLocations() {
            return null
        }

        @Override
        graphql.ErrorClassification getErrorType() {
            return graphql.ErrorType.DataFetchingException
        }
    }

    static class ResolvableException extends RuntimeException {
        ResolvableException() {
            super("boom")
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLOverHttpSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                type Query {
                    hello: String
                    echo(n: Int!): Int
                    text(value: String!): String
                    failing: String
                    notFound: String
                    resolved: String
                    slow: String
                    slowSync: String
                    blockedSync: String
                    hang: String
                    tenant: String
                    locale: String
                    threadName: String
                    node: Node
                }
                type Node { name: String, child: Node }
                type Mutation { bump: Int }
                type Subscription { ticks: Int }
            """)
            AtomicInteger bumps = new AtomicInteger()
            def counting = { DataFetcher fetcher ->
                { env -> EXECUTIONS.incrementAndGet(); fetcher.get(env) } as DataFetcher
            }
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", counting({ "world" } as DataFetcher))
                            .dataFetcher("echo", counting({ env -> env.getArgument("n") } as DataFetcher))
                            .dataFetcher("text", { env -> env.getArgument("value") } as DataFetcher)
                            .dataFetcher("failing", { throw new IllegalStateException("secret detail") } as DataFetcher)
                            .dataFetcher("notFound", { throw new NotFoundException() } as DataFetcher)
                            .dataFetcher("resolved", { throw new ResolvableException() } as DataFetcher)
                            .dataFetcher("slow", { env -> CompletableFuture.supplyAsync { sleep(2000); "late" } } as DataFetcher)
                            .dataFetcher("slowSync", { env -> sleep(1000); "late" } as DataFetcher)
                            .dataFetcher("hang", { env -> HANG_STARTED.get().countDown(); new CompletableFuture<String>() } as DataFetcher)
                            .dataFetcher("blockedSync", { env ->
                                BLOCKED_RELEASE.get().await(10, TimeUnit.SECONDS)
                                BLOCKED_RETURNED.set(true)
                                "late"
                            } as DataFetcher)
                            .dataFetcher("tenant", { env -> env.graphQlContext.get("tenant") } as DataFetcher)
                            .dataFetcher("locale", { env -> env.locale.toLanguageTag() } as DataFetcher)
                            .dataFetcher("threadName", { env -> Thread.currentThread().name } as DataFetcher)
                            .dataFetcher("node", { [name: "root", child: [name: "child", child: [name: "leaf"]]] } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                            .dataFetcher("bump", counting({ bumps.incrementAndGet() } as DataFetcher)))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("ticks", { reactor.core.publisher.Flux.just(1) } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    @ServerFilter("/graphql")
    @Requires(property = "spec.name", value = "GraphQLOverHttpSpec")
    static class ReplacingFilter {
        @RequestFilter
        @Nullable HttpRequest<?> replace(HttpRequest<?> request) {
            String kind = request.headers.get("X-Replace-Body")
            if (kind == null) {
                return null
            }
            if (kind == "wrapped") {
                // a wrapper of a wrapper, neither with a body of its own
                return new HttpRequestWrapper(new HttpRequestWrapper(request))
            }
            String body = '{"query":"{ echo(n: 7) }"}'
            Object replacement = kind == "bytes" ? body.getBytes(java.nio.charset.StandardCharsets.UTF_8)
                    : kind == "map" ? [query: "{ echo(n: 7) }"]
                    : body
            return request.mutate().body(replacement)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLOverHttpSpec")
    static class CancellationWatcher implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            CompletionStage<ExecutionResult> stage = chain.proceed(request)
            if (request.extensions.get("watch")) {
                stage.whenComplete { r, e ->
                    if (e instanceof CancellationException) {
                        WATCHED_CANCELLED.get().countDown()
                    }
                }
            }
            return stage
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLOverHttpSpec")
    static class TenantInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            Object tenant = request.extensions.get("tenant")
            if (tenant != null) {
                request.configureExecutionInput { it.graphQLContext([tenant: tenant]) }
            }
            return chain.proceed(request)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLOverHttpSpec")
    static class GateInterceptor implements GraphQLInterceptor {
        @Override
        int getOrder() {
            return -10
        }

        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            Object deny = request.extensions.get("deny")
            if (deny == "refused") {
                throw new HttpStatusException(HttpStatus.FORBIDDEN, "Refused")
            }
            if (deny == "failed") {
                return CompletableFuture.failedFuture(new IllegalStateException("secret detail"))
            }
            if (request.httpRequest?.headers?.get("X-Deny")) {
                request.httpResponse.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "Denied")
            }
            String vary = request.httpRequest?.headers?.get("X-Vary")
            if (vary) {
                request.httpResponse.header(HttpHeaders.VARY, vary)
            }
            if (request.httpRequest?.headers?.get("X-Bad-Request")) {
                return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult()
                        .addError(graphql.GraphqlErrorBuilder.newError().message("Bad request").errorType(GraphQLErrorType.BAD_REQUEST).build())
                        .build())
            }
            if (request.httpRequest?.headers?.get("X-Cached")) {
                request.httpResponse.header("X-Cache", "hit")
                return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().data([hello: "cached"]).build())
            }
            return chain.proceed(request)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLOverHttpSpec")
    static class Resolver implements GraphQLExceptionResolver {
        @Override
        GraphQLError resolve(Throwable exception, GraphQLError error) {
            if (exception instanceof ResolvableException) {
                return GraphqlErrorBuilder.newError()
                        .message("Resolved: " + exception.message)
                        .path(error.path)
                        .locations(error.locations)
                        .build()
            }
            return null
        }
    }
}
