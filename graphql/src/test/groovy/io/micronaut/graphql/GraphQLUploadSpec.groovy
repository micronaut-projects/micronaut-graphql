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
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.http.multipart.CompletedFileUpload
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.nio.charset.StandardCharsets

/**
 * Checks the built-in {@code Upload} scalar with multipart requests, end to end.
 */
class GraphQLUploadSpec extends Specification {

    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, [
            "spec.name"                      : GraphQLUploadSpec.simpleName,
            "graphql.http.multipart.enabled" : true,
    ])

    @AutoCleanup
    HttpClient httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)

    void "a multipart mutation receives the file of an Upload variable"() {
        when:
        Answer answer = send(multipart(
                '{"query":"mutation ($file: Upload!) { upload(file: $file) { name contentType size content } }","variables":{"file":null}}',
                '{"0":["variables.file"]}',
                [["0", "hello.txt", "hello world"]]))

        then:
        answer.status == 200
        answer.body == [data: [upload: [name: "hello.txt", contentType: "text/plain", size: 11, content: "hello world"]]]
    }

    void "a multipart mutation receives the files of a list of Upload in an input object"() {
        when:
        Answer answer = send(multipart(
                '{"query":"mutation ($input: UploadInput!) { uploadMany(input: $input) { name content } }","variables":{"input":{"files":[null,null]}}}',
                '{"a":["variables.input.files.0"],"b":["variables.input.files.1"]}',
                [["a", "a.txt", "first"], ["b", "b.txt", "second"]]))

        then:
        answer.status == 200
        answer.body == [data: [uploadMany: [[name: "a.txt", content: "first"], [name: "b.txt", content: "second"]]]]
    }

    void "one file can be mapped to several variables"() {
        when:
        Answer answer = send(multipart(
                '{"query":"mutation ($input: UploadInput!) { uploadMany(input: $input) { name } }","variables":{"input":{"files":[null,null]}}}',
                '{"0":["variables.input.files.0","variables.input.files.1"]}',
                [["0", "same.txt", "x"]]))

        then:
        answer.status == 200
        answer.body == [data: [uploadMany: [[name: "same.txt"], [name: "same.txt"]]]]
    }

    void "an Upload variable given as JSON is a variable coercion failure"() {
        when:
        Answer answer = send(HttpRequest.POST("/graphql",
                '{"query":"mutation ($file: Upload!) { upload(file: $file) { name } }","variables":{"file":"hello.txt"}}')
                .contentType(MediaType.APPLICATION_JSON_TYPE))

        then:
        answer.status == 422
        !answer.body.containsKey("data")
        answer.body.errors[0].message.contains("Upload must be a file of a multipart request")
    }

    void "an Upload written in the document fails validation"() {
        when:
        Answer answer = send(HttpRequest.POST("/graphql", '{"query":"mutation { upload(file: \\"hello.txt\\") { name } }"}')
                .contentType(MediaType.APPLICATION_JSON_TYPE))

        then:
        answer.status == 422
        !answer.body.containsKey("data")
        answer.body.errors[0].extensions.classification == "ValidationError"
    }

    void "the scalar is named Upload and is an input type"() {
        expect:
        GraphQLUploadScalar.UPLOAD.name == "Upload"
        GraphQLUploadScalar.NAME == "Upload"

        when:
        GraphQLUploadScalar.UPLOAD.coercing.serialize("x", graphql.GraphQLContext.getDefault(), Locale.ROOT)

        then:
        thrown(graphql.schema.CoercingSerializeException)
    }

    private static MutableHttpRequest<?> multipart(String operations, String map, List<List<String>> files) {
        MultipartBody.Builder builder = MultipartBody.builder()
                .addPart("operations", operations)
                .addPart("map", map)
        files.each { List<String> file ->
            builder.addPart(file[0], file[1], MediaType.TEXT_PLAIN_TYPE, file[2].getBytes(StandardCharsets.UTF_8))
        }
        return HttpRequest.POST("/graphql", builder.build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")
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
                body: body ? embeddedServer.applicationContext.getBean(JsonMapper).readValue(body, Argument.OBJECT_ARGUMENT) : null)
    }

    static class Answer {
        int status
        def body
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLUploadSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                scalar Upload
                input UploadInput { files: [Upload!]! }
                type FileInfo { name: String, contentType: String, size: Int, content: String }
                type Query { hello: String }
                type Mutation {
                    upload(file: Upload!): FileInfo
                    uploadMany(input: UploadInput!): [FileInfo!]!
                }
            """)
            def info = { CompletedFileUpload file ->
                [name       : file.filename,
                 contentType: file.contentType.map { it.name }.orElse(null),
                 size       : file.size,
                 content    : file.inputStream.withCloseable { new String(it.readAllBytes(), StandardCharsets.UTF_8) }]
            }
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .scalar(GraphQLUploadScalar.UPLOAD)
                    .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("hello", { "world" } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                            .dataFetcher("upload", { env -> info(env.getArgument("file") as CompletedFileUpload) } as DataFetcher)
                            .dataFetcher("uploadMany", { env ->
                                (env.getArgument("input") as Map).files.collect { info(it as CompletedFileUpload) }
                            } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
