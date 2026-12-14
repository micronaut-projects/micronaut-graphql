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
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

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
                headers: response.headers.asMap().collectEntries { k, v -> [k, v[0]] },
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
            return chain.proceed(request)
        }
    }
}
