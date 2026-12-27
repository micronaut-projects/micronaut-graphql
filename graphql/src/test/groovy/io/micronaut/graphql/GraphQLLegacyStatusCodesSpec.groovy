package io.micronaut.graphql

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
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.http.uri.UriBuilder
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

/**
 * Checks what {@code graphql.http.legacy-status-codes} keeps of the responses of versions before 6.0.
 */
class GraphQLLegacyStatusCodesSpec extends Specification {

    static final String GRAPHQL_RESPONSE = GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON
    static final String JSON_UTF8 = "application/json;charset=utf-8"
    static final String GRAPHQL_RESPONSE_UTF8 = GRAPHQL_RESPONSE + ";charset=utf-8"

    @AutoCleanup
    EmbeddedServer embeddedServer

    @AutoCleanup
    HttpClient httpClient

    def setup() {
        start(["graphql.http.legacy-status-codes": true])
    }

    void "a request that fails once executed gets 200 and application/json for a client that sends #accept"() {
        when:
        Answer answer = post('{"query":"' + query + '"' + variables + '}', accept)

        then:
        answer.status == 200
        answer.contentType == JSON_UTF8
        answer.body.errors[0].message.contains(message)
        !answer.body.containsKey("data")

        where:
        accept             | query                       | variables            | message
        null               | "{ hello"                   | ""                   | "Invalid syntax"
        "*/*"              | "{ hello"                   | ""                   | "Invalid syntax"
        "*/*"              | "{ nope }"                  | ""                   | "nope"
        "application/*"    | "{ nope }"                  | ""                   | "nope"
        "text/html, */*;q=0.8" | "{ nope }"               | ""                   | "nope"
        "application/json" | "{ nope }"                  | ""                   | "nope"
        null               | 'query($n: Int!) { echo(n: $n) }' | ',"variables":{"n":"x"}' | "Variable 'n'"
    }

    void "a successful request gets application/json for a client that sends #accept, as before 6.0"() {
        when:
        Answer answer = post('{"query":"{ hello }"}', accept)

        then:
        answer.status == 200
        answer.contentType == JSON_UTF8
        answer.body == [data: [hello: "world"]]

        where:
        accept << [null, "*/*", "application/*"]
    }

    void "a client that names application/graphql-response+json keeps the 4xx status: #accept"() {
        when:
        Answer answer = post('{"query":"{ nope }"}', accept)

        then:
        answer.status == 422
        answer.contentType == GRAPHQL_RESPONSE_UTF8

        where:
        accept << [GRAPHQL_RESPONSE, GRAPHQL_RESPONSE + ", */*", GRAPHQL_RESPONSE + ", application/json"]
    }

    void "a POST without a query gets 200 and the error, where versions before 6.0 executed an empty document: #body"() {
        when:
        Answer answer = post(body, accept)

        then:
        answer.status == 200
        answer.contentType == JSON_UTF8
        answer.body == [errors: [[message: "The query parameter is required"]]]

        where:
        body                                | accept
        '{}'                                | null
        '{"query":null}'                    | "*/*"
        '{"operationName":"op"}'            | "application/json"
    }

    void "a POST without a query keeps 422 for a client that names application/graphql-response+json"() {
        when:
        Answer answer = post('{}', GRAPHQL_RESPONSE)

        then:
        answer.status == 422
        answer.contentType == GRAPHQL_RESPONSE_UTF8
    }

    void "a blank application/graphql document gets #status and the error, for a client that sends #accept"() {
        given:
        start(["graphql.http.legacy-status-codes": legacy, "graphql.http.legacy-content-types": true])

        when:
        Answer answer = send(HttpRequest.POST("/graphql", "  ").contentType(MediaType.APPLICATION_GRAPHQL_TYPE).accept(accept))

        then:
        answer.status == status
        answer.contentType == contentType
        answer.body == [errors: [[message: "The GraphQL request body is required"]]]

        where:
        legacy | accept             | status | contentType
        true   | "application/json" | 200    | JSON_UTF8
        true   | GRAPHQL_RESPONSE   | 422    | GRAPHQL_RESPONSE_UTF8
        false  | "application/json" | 422    | GRAPHQL_RESPONSE_UTF8
    }

    void "a multipart POST without a query gets 200 and the error"() {
        given:
        start(["graphql.http.legacy-status-codes": true, "graphql.http.multipart.enabled": true])

        when:
        Answer answer = send(HttpRequest.POST("/graphql", MultipartBody.builder()
                .addPart("operations", '{"variables":{}}')
                .addPart("map", "{}")
                .build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true"))

        then:
        answer.status == 200
        answer.contentType == JSON_UTF8
        answer.body == [errors: [[message: "The query parameter is required"]]]
    }

    void "a request that is not well-formed HTTP keeps its 4xx status: #description"() {
        when:
        Answer answer = send(request)

        then:
        answer.status == status
        answer.contentType == GRAPHQL_RESPONSE_UTF8
        answer.body.errors.size() == 1

        where:
        description                     | request                                                                                                  | status
        "a body that is not JSON"       | HttpRequest.POST("/graphql", "{").contentType(MediaType.APPLICATION_JSON_TYPE)                           | 400
        "a body that is not an object"  | HttpRequest.POST("/graphql", '"x"').contentType(MediaType.APPLICATION_JSON_TYPE)                         | 400
        "a batch, which is not enabled" | HttpRequest.POST("/graphql", '[{"query":"{ hello }"}]').contentType(MediaType.APPLICATION_JSON_TYPE)     | 400
        "a query that is not a string"  | HttpRequest.POST("/graphql", '{"query":{}}').contentType(MediaType.APPLICATION_JSON_TYPE)                | 422
        "an unsupported content type"   | HttpRequest.POST("/graphql", "query=x").contentType(MediaType.APPLICATION_FORM_URLENCODED_TYPE)          | 415
        "no acceptable media type"      | HttpRequest.POST("/graphql", '{"query":"{ hello }"}').contentType(MediaType.APPLICATION_JSON_TYPE).accept("text/html") | 406
        "a GET mutation"                | HttpRequest.GET(UriBuilder.of("/graphql").queryParam("query", "mutation { bump }").build())             | 405
        "a GET without a query"         | HttpRequest.GET("/graphql")                                                                              | 422
    }

    void "without legacy status codes a client that sends #accept gets the 4xx status"() {
        given:
        start([:])

        when:
        Answer answer = post(body, accept)

        then:
        answer.status == 422
        answer.contentType == GRAPHQL_RESPONSE_UTF8

        where:
        body                   | accept
        '{"query":"{ nope }"}' | null
        '{"query":"{ nope }"}' | "*/*"
        '{}'                   | null
        '{}'                   | "*/*"
    }

    private Answer post(String body, String accept) {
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
                body: body ? embeddedServer.applicationContext.getBean(JsonMapper).readValue(body, Argument.OBJECT_ARGUMENT) : null)
    }

    private void start(Map<String, Object> properties) {
        httpClient?.close()
        embeddedServer?.close()
        embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": GraphQLLegacyStatusCodesSpec.simpleName] + properties)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)
    }

    static class Answer {
        int status
        String contentType
        def body
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLLegacyStatusCodesSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                type Query { hello: String, echo(n: Int!): Int }
                type Mutation { bump: Int }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            .dataFetcher("echo", { env -> env.getArgument("n") } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                            .dataFetcher("bump", { 1 } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
