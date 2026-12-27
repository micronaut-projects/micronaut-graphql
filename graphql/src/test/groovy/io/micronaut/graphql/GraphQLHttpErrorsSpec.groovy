package io.micronaut.graphql

import graphql.ExecutionResult
import groovy.transform.CompileStatic
import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.RequestFilter
import io.micronaut.http.annotation.ServerFilter
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/**
 * Checks that every error the GraphQL endpoint answers with is GraphQL-shaped.
 */
class GraphQLHttpErrorsSpec extends Specification {

    static final String GRAPHQL_RESPONSE = GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON

    @AutoCleanup
    EmbeddedServer embeddedServer

    @AutoCleanup
    HttpClient httpClient

    def setup() {
        start([:])
    }

    void "an interceptor that refuses with an HttpStatusException that has a body and no message gets its status: #description"() {
        when:
        Answer answer = post('{"query":"{ hello }","extensions":{"refuse":"' + kind + '"}}')

        then:
        answer.status == 403
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.body == [errors: [[message: message]]]

        where:
        description    | kind   | message
        "a text body"  | "text" | "Go away"
        "another body" | "map"  | "Forbidden"
    }

    void "an operation of a batch refused with an HttpStatusException that has a body and no message gets its reason"() {
        given:
        start(["graphql.http.batching.enabled": true])

        when:
        Answer answer = post('[{"query":"{ hello }","extensions":{"refuse":"map"}}, {"query":"{ hello }"}]')

        then:
        answer.status == 200
        answer.body == [[errors: [[message: "Forbidden"]]], [data: [hello: "world"]]]
    }

    void "a body over the maximum request size gets 413 and a GraphQL-shaped error"() {
        given:
        start(["micronaut.server.max-request-size": 1024])

        when:
        Answer answer = post('{"query":"{ hello }","variables":{"padding":"' + ("x" * 4096) + '"}}')

        then:
        answer.status == 413
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.body.errors.size() == 1
        answer.body.errors[0].message instanceof String
        answer.body.keySet() == ["errors"] as Set
    }

    void "a chunked body over the maximum request size gets 413 and a GraphQL-shaped error"() {
        given:
        start(["micronaut.server.max-request-size": 1024])
        byte[] chunk = ("x" * 512).bytes

        when: "the body has no Content-Length and arrives slowly, so it is only found too large while the endpoint reads it"
        Answer answer = send(HttpRequest.POST("/graphql", reactor.core.publisher.Flux.just(
                '{"query":"{ hello }","variables":{"padding":"'.bytes, chunk, chunk, chunk, '"}}'.bytes)
                .delayElements(java.time.Duration.ofMillis(100)))
                .contentType(MediaType.APPLICATION_JSON_TYPE))

        then:
        answer.status == 413
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.body.keySet() == ["errors"] as Set
    }

    void "a multipart body over the maximum request size gets 413 and a GraphQL-shaped error"() {
        given:
        start(["micronaut.server.max-request-size": 1024, "graphql.http.multipart.enabled": true])

        when:
        Answer answer = send(HttpRequest.POST("/graphql", io.micronaut.http.client.multipart.MultipartBody.builder()
                .addPart("operations", '{"query":"{ hello }"}')
                .addPart("map", "{}")
                .addPart("padding", "x" * 4096)
                .build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true"))

        then:
        answer.status == 413
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.body.keySet() == ["errors"] as Set
    }

    void "a body over the maximum request size on another route keeps the Micronaut error body"() {
        given:
        start(["micronaut.server.max-request-size": 1024])

        when:
        Answer answer = send(HttpRequest.POST("/other", "x" * 4096).contentType(MediaType.TEXT_PLAIN_TYPE))

        then:
        answer.status == 413
        !answer.contentType.startsWith(GRAPHQL_RESPONSE)
        !answer.body.containsKey("errors")
    }

    void "a response that cannot be serialized gets 500 and a GraphQL-shaped error"() {
        when:
        Answer answer = post('{"query":"{ hello }","extensions":{"unserializable":true}}')

        then:
        answer.status == 500
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.body == [errors: [[message: "Internal server error"]]]
    }

    void "a batch whose response cannot be serialized gets 500 and a GraphQL-shaped error"() {
        given:
        start(["graphql.http.batching.enabled": true])

        when:
        Answer answer = post('[{"query":"{ hello }","extensions":{"unserializable":true}}]')

        then:
        answer.status == 500
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.body == [errors: [[message: "Internal server error"]]]
    }

    void "a method the endpoint does not handle gets 405 and a GraphQL-shaped error"() {
        when:
        Answer answer = send(HttpRequest.PUT("/graphql", '{"query":"{ hello }"}').contentType(MediaType.APPLICATION_JSON_TYPE))

        then:
        answer.status == 405
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.headers.get(HttpHeaders.ALLOW)
        answer.body.keySet() == ["errors"] as Set
        answer.headers.get(HttpHeaders.VARY) == HttpHeaders.ACCEPT
    }

    void "an error of the endpoint at #requestPath is GraphQL-shaped when graphql.path is #path"() {
        given:
        start(["graphql.path": path] + (contextPath ? ["micronaut.server.context-path": contextPath] : [:]))

        when:
        Answer answer = send(HttpRequest.PUT(requestPath, '{"query":"{ hello }"}').contentType(MediaType.APPLICATION_JSON_TYPE))

        then:
        answer.status == 405
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.body.keySet() == ["errors"] as Set

        where:
        path           | contextPath | requestPath
        "/api/graphql" | null        | "/api/graphql"
        "api/graphql"  | null        | "/api/graphql"
        "/graphql"     | "/app"      | "/app/graphql"
        "graphql"      | "/app"      | "/app/graphql"
        "graphql"      | "app"       | "/app/graphql"
    }

    void "a filter that refuses a request to the endpoint gets a GraphQL-shaped error: #accept"() {
        when:
        MutableHttpRequest<?> request = HttpRequest.POST("/graphql", '{"query":"{ hello }"}')
                .contentType(MediaType.APPLICATION_JSON_TYPE)
                .header("X-Filter-Refuse", "true")
        Answer answer = send(accept ? request.accept(accept) : request)

        then:
        answer.status == 401
        answer.contentType == GRAPHQL_RESPONSE + ";charset=utf-8"
        answer.body == [errors: [[message: "Log in first"]]]

        where:
        accept << [null, "text/html", "application/json"]
    }

    void "an exception on another route keeps the Micronaut error body"() {
        when:
        Answer answer = send(HttpRequest.GET("/other/boom"))

        then:
        answer.status == 500
        !answer.contentType.startsWith(GRAPHQL_RESPONSE)
        !answer.body.containsKey("errors")
    }

    void "a HEAD request for an error keeps the empty body"() {
        when:
        HttpResponse<?> response
        try {
            response = httpClient.toBlocking().exchange(HttpRequest.HEAD("/graphql").header("X-Filter-Refuse", "true"))
        } catch (HttpClientResponseException e) {
            response = e.response
        }

        then:
        response.status() == HttpStatus.UNAUTHORIZED
        !response.body.present
    }

    private Answer post(String body) {
        return send(HttpRequest.POST("/graphql", body).contentType(MediaType.APPLICATION_JSON_TYPE))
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
                headers: response.headers.asMap().collectEntries(new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)) { k, v -> [k, v[0]] },
                body: body ? embeddedServer.applicationContext.getBean(JsonMapper).readValue(body, Argument.OBJECT_ARGUMENT) : null)
    }

    private void start(Map<String, Object> properties) {
        httpClient?.close()
        embeddedServer?.close()
        embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": GraphQLHttpErrorsSpec.simpleName] + properties)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)
    }

    static class Answer {
        int status
        String contentType
        Map<String, String> headers
        def body
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLHttpErrorsSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("type Query { hello: String }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("hello", { "world" } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    @Singleton
    @CompileStatic // so that the cast picks the constructor that takes a body
    @Requires(property = "spec.name", value = "GraphQLHttpErrorsSpec")
    static class RefusingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            Object refuse = request.extensions.get("refuse")
            if (refuse == "text") {
                throw new HttpStatusException(HttpStatus.FORBIDDEN, (Object) "Go away")
            }
            if (refuse == "map") {
                throw new HttpStatusException(HttpStatus.FORBIDDEN, (Object) [reason: "denied"])
            }
            if (request.extensions.get("unserializable")) {
                return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult()
                        .data([hello: new Unserializable()]).build())
            }
            return chain.proceed(request)
        }
    }

    static class Unserializable {
        String getValue() {
            throw new IllegalStateException("not serializable")
        }
    }

    @ServerFilter("/graphql")
    @Requires(property = "spec.name", value = "GraphQLHttpErrorsSpec")
    static class RefusingFilter {
        @RequestFilter
        void refuse(HttpRequest<?> request) {
            if (request.headers.contains("X-Filter-Refuse")) {
                throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "Log in first")
            }
        }
    }

    @Controller("/other")
    @Requires(property = "spec.name", value = "GraphQLHttpErrorsSpec")
    static class OtherController {
        @Post(consumes = MediaType.TEXT_PLAIN)
        String echo(@Body String body) {
            return body
        }

        @Get("/boom")
        String boom() {
            throw new IllegalStateException("boom")
        }
    }
}
