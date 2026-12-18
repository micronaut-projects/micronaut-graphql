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

package io.micronaut.configuration.graphql

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.ExecutionResultImpl
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.Scalars
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLObjectType
import graphql.schema.GraphQLSchema
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Requires
import io.micronaut.context.env.Environment
import io.micronaut.core.annotation.Nullable
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.MediaType
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.annotation.Body
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.Post
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.cookie.Cookie
import io.micronaut.http.multipart.CompletedFileUpload
import io.micronaut.http.uri.UriBuilder
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

import static io.micronaut.http.MediaType.APPLICATION_GRAPHQL
import static io.micronaut.http.MediaType.APPLICATION_JSON

/**
 * @author Marcel Overdijk
 * @since 1.0
 */
class GraphQLControllerSpec extends Specification {

    @AutoCleanup
    EmbeddedServer embeddedServer

    @AutoCleanup
    HttpClient httpClient

    GraphQL graphQL
    GraphQLControllerClient graphQLClient

    ExecutionInput executionInput
    List<ExecutionInput> executionInputs
    String uploadedPartName
    String uploadedFilename
    byte[] uploadedBytes

    CompletableFuture<ExecutionResult> executionResult = CompletableFuture.completedFuture(
            ExecutionResultImpl.newExecutionResult()
                    .data("bar")
                    .build())

    def setup() {
        graphQL = Mock()
        graphQL.getGraphQLSchema() >> GraphQLSchema.newSchema()
                .query(GraphQLObjectType.newObject()
                        .name("Query")
                        .field(GraphQLFieldDefinition.newFieldDefinition()
                                .name("foo")
                                .type(Scalars.GraphQLString)
                                .build())
                        .build())
                .build()
        graphQL.transform(_) >> graphQL
        GraphQLControllerSpecFactory.graphQL = graphQL
        embeddedServer = ApplicationContext.run(
                EmbeddedServer,
                ["spec.name": GraphQLControllerSpec.simpleName],
                Environment.TEST)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.getURL())
        graphQLClient = embeddedServer.applicationContext.getBean(GraphQLControllerClient)
        executionInput = null
        executionInputs = []
        uploadedPartName = null
        uploadedFilename = null
        uploadedBytes = null
        _ * graphQL.executeAsync(_) >> { ExecutionInput executionInput ->
            this.executionInput = executionInput
            this.executionInputs << executionInput
            def uploadedFiles = executionInput.variables?.input?.files
            if (uploadedFiles instanceof List && uploadedFiles[0] instanceof CompletedFileUpload) {
                CompletedFileUpload file = uploadedFiles[0] as CompletedFileUpload
                uploadedPartName = file.name
                uploadedFilename = file.filename
                uploadedBytes = file.bytes
            }
            if (executionInput.query == "{ testHeaders }") {
                GraphQLContext graphQlContext = executionInput.getGraphQLContext()

                MutableHttpResponse httpResponse = graphQlContext.get("httpResponse")

                assert httpResponse: "HTTP response can not be null"

                httpResponse.header("X-Foo", "bar")
                httpResponse.cookie(Cookie.of("foo", "bar"))
            }
            return executionResult
        }
    }

    void "test get with query parameter"() {
        given:
        String query = "{ foo }"

        when:
        GraphQLResponseBody response = graphQLClient.get(query, null, null)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == query
        executionInput.operationName == null
        executionInput.variables == [:]
    }

    void "test get with query and operation name parameters"() {
        given:
        String query = "query myQuery { foo }"
        String operationName = "myQuery"

        when:
        GraphQLResponseBody response = graphQLClient.get(query, operationName, null)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == query
        executionInput.operationName == operationName
        executionInput.variables == [:]
    }

    void "test get with query, operation name and variables parameters"() {
        given:
        String query = "query myQuery { foo }"
        String operationName = "myQuery"
        String variables = '{"variable": "variableValue"}'

        when:
        GraphQLResponseBody response = graphQLClient.get(query, operationName, variables)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == query
        executionInput.operationName == operationName
        executionInput.variables == ["variable": "variableValue"]
    }

    void "test post with query parameter"() {
        given:
        String query = "{ foo }"

        when:
        GraphQLResponseBody response = postWithQueryParameters(query, null, null)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == query
        executionInput.operationName == null
        executionInput.variables == [:]
    }

    void "test post with query and operation name parameters"() {
        given:
        String query = "query myQuery { foo }"
        String operationName = "myQuery"

        when:
        GraphQLResponseBody response = postWithQueryParameters(query, operationName, null)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == query
        executionInput.operationName == operationName
        executionInput.variables == [:]
    }

    void "test post with query, operation name and variables parameters"() {
        given:
        String query = "query myQuery { foo }"
        String operationName = "myQuery"
        String variables = '{"variable": "variableValue"}'

        when:
        GraphQLResponseBody response = postWithQueryParameters(query, operationName, variables)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == query
        executionInput.operationName == operationName
        executionInput.variables == ["variable": "variableValue"]
    }

    void "test post with application/json body with query json field"() {
        given:
        GraphQLRequestBody body = new GraphQLRequestBody()
        body.query = "{ foo }"

        when:
        GraphQLResponseBody response = graphQLClient.post(body)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == body.query
        executionInput.operationName == null
        executionInput.variables == [:]
    }

    void "test post with application/json body with query and operation name json fields"() {
        given:
        GraphQLRequestBody body = new GraphQLRequestBody()
        body.query = "query myQuery { foo }"
        body.operationName = "myQuery"

        when:
        GraphQLResponseBody response = graphQLClient.post(body)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == body.query
        executionInput.operationName == body.operationName
        executionInput.variables == [:]
    }

    void "test post with application/json body with query, operation name and variables json fields"() {
        given:
        GraphQLRequestBody body = new GraphQLRequestBody()
        body.query = "query myQuery { foo }"
        body.operationName = "myQuery"
        body.variables = ["variable": "variableValue"]

        when:
        GraphQLResponseBody response = graphQLClient.post(body)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == body.query
        executionInput.operationName == body.operationName
        executionInput.variables == body.variables
    }

    void "test post with application/json batch body"() {
        given:
        String body = '''
[
  {"query":"{ foo }"},
  {"query":"query myQuery { foo }","operationName":"myQuery","variables":{"variable":"variableValue"}}
]
'''

        when:
        HttpResponse<List<GraphQLResponseBody>> response = httpClient.toBlocking().exchange(
                io.micronaut.http.HttpRequest.POST("/graphql", body).contentType(APPLICATION_JSON),
                Argument.listOf(GraphQLResponseBody))
        List<GraphQLResponseBody> batchResponse = response.body()

        then:
        response.status() == HttpStatus.OK
        batchResponse*.specification*.data == ["bar", "bar"]

        and:
        executionInputs.size() == 2
        executionInputs*.query == ["{ foo }", "query myQuery { foo }"]
        executionInputs*.operationName == [null, "myQuery"]
        executionInputs*.variables == [[:], ["variable": "variableValue"]]
    }

    void "test post with application/graphql body"() {
        given:
        String body = "{ foo }"

        when:
        GraphQLResponseBody response = graphQLClient.post(body)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInputs.size() == 1
        executionInput.query == body
        executionInput.operationName == null
        executionInput.variables == [:]
    }

    void "test post with multipart form data body"() {
        given:
        String query = "mutation (\$input: UploadInput!) { upload(input: \$input) }"
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", """{"query":"${query}","variables":{"input":{"files":[null]}}}""")
                .addPart("map", '{"0":["variables.input.files.0"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        GraphQLResponseBody response = httpClient.toBlocking().retrieve(request, GraphQLResponseBody)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInput.query == query
        executionInput.operationName == null
        executionInput.variables.input.files[0] instanceof CompletedFileUpload

        and:
        uploadedPartName == "0"
        uploadedFilename == "upload.txt"
        uploadedBytes == "file-body".bytes
    }

    void "test post with multipart form data body defaults null query and variables"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":null,"variables":null}')
                .addPart("map", '{}')
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        GraphQLResponseBody response = httpClient.toBlocking().retrieve(request, GraphQLResponseBody)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInput.query == ""
        executionInput.operationName == null
        executionInput.variables == [:]
    }

    void "test post with multipart form data body can map one upload to multiple variables"() {
        given:
        String query = "mutation (\$input: UploadInput!) { upload(input: \$input) }"
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", """{"query":"${query}","variables":{"input":{"files":[null,null]}}}""")
                .addPart("map", '{"0":["variables.input.files.0","variables.input.files.1"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        GraphQLResponseBody response = httpClient.toBlocking().retrieve(request, GraphQLResponseBody)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInput.query == query
        executionInput.operationName == null
        executionInput.variables.input.files[0] instanceof CompletedFileUpload
        executionInput.variables.input.files[1] instanceof CompletedFileUpload
        executionInput.variables.input.files[0].filename == "upload.txt"
        executionInput.variables.input.files[1].filename == "upload.txt"

        and:
        uploadedPartName == "0"
        uploadedFilename == "upload.txt"
        uploadedBytes == "file-body".bytes
    }

    void "test post with multipart form data body accepts string mapping entry"() {
        given:
        String query = "mutation (\$input: UploadInput!) { upload(input: \$input) }"
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", """{"query":"${query}","variables":{"input":{"files":[null]}}}""")
                .addPart("map", '{"0":"variables.input.files.0"}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        GraphQLResponseBody response = httpClient.toBlocking().retrieve(request, GraphQLResponseBody)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInput.query == query
        executionInput.operationName == null
        executionInput.variables.input.files[0] instanceof CompletedFileUpload
        executionInput.variables.input.files[0].filename == "upload.txt"
    }

    void "test post with multipart form data body can map upload into nested object list path"() {
        given:
        String query = "mutation (\$input: UploadInput!) { upload(input: \$input) }"
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", """{"query":"${query}","variables":{"input":{"files":[{"attachment":null}]}}}""")
                .addPart("map", '{"0":["variables.input.files.0.attachment"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        GraphQLResponseBody response = httpClient.toBlocking().retrieve(request, GraphQLResponseBody)

        then:
        response.getSpecification()["data"] == "bar"

        and:
        executionInput.query == query
        executionInput.operationName == null
        executionInput.variables.input.files[0].attachment instanceof CompletedFileUpload
        executionInput.variables.input.files[0].attachment.filename == "upload.txt"
    }

    void "test post with multipart form data body requires operations part"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("map", '{}')
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Missing multipart field: operations")
        executionInput == null
    }

    void "test post with multipart form data body rejects malformed operations json"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", "{")
                .addPart("map", '{}')
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
        e.response.getBody(String).orElse("").contains("Invalid JSON in GraphQL request body")
        executionInput == null
    }

    void "test post with multipart form data body rejects missing mapped file part"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":{"files":[null]}}}')
                .addPart("map", '{"0":["variables.input.files.0"]}')
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Missing multipart field: 0")
        executionInput == null
    }

    void "test post with multipart form data body rejects invalid mapping payload"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":{"files":[null]}}}')
                .addPart("map", '{"0":[1]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Invalid multipart mapping payload")
        executionInput == null
    }

    void "test post with multipart form data body rejects unsupported variable path"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":{"files":[null]}}}')
                .addPart("map", '{"0":["input.files.0"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Unsupported multipart variable path: input.files.0")
        executionInput == null
    }

    void "test post with multipart form data body rejects unknown list index"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":{"files":[null]}}}')
                .addPart("map", '{"0":["variables.input.files.1"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Unknown multipart variable path: variables.input.files.1")
        executionInput == null
    }

    void "test post with multipart form data body rejects non-numeric list index"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":{"files":[null]}}}')
                .addPart("map", '{"0":["variables.input.files.foo"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Unknown multipart variable path: variables.input.files.foo")
        executionInput == null
    }

    void "test post with multipart form data body rejects negative list index"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":{"files":[null]}}}')
                .addPart("map", '{"0":["variables.input.files.-1"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Unknown multipart variable path: variables.input.files.-1")
        executionInput == null
    }

    void "test post with multipart form data body requires map part"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{}}')
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Missing multipart field: map")
        executionInput == null
    }

    void "test post with multipart form data body rejects malformed map json"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":{"files":[null]}}}')
                .addPart("map", "{")
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
        e.response.getBody(String).orElse("").contains("Invalid JSON in GraphQL variables")
        executionInput == null
    }

    void "test post with multipart form data body rejects non-file upload parts"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":null}}')
                .addPart("map", '{"textField":["variables.input"]}')
                .addPart("textField", "not a file")
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Multipart field is not a file upload: textField")
        executionInput == null
    }

    void "test post with multipart form data body rejects missing object variable target"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{}}')
                .addPart("map", '{"0":["variables.input"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Invalid multipart variable path: variables.input")
        executionInput == null
    }

    void "test post with multipart form data body rejects non-null variable target"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":"existing"}}')
                .addPart("map", '{"0":["variables.input"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Invalid multipart variable path: variables.input")
        executionInput == null
    }

    void "test post with multipart form data body rejects non-null list variable target"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":{"files":["existing"]}}}')
                .addPart("map", '{"0":["variables.input.files.0"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Invalid multipart variable path: variables.input.files.0")
        executionInput == null
    }

    void "test post with multipart form data body rejects nested path through scalar value"() {
        given:
        MultipartBody body = MultipartBody.builder()
                .addPart("operations", '{"query":"","variables":{"input":"existing"}}')
                .addPart("map", '{"0":["variables.input.file.name"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
        HttpRequest<?> request = HttpRequest.POST("/graphql", body)
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true")

        when:
        httpClient.toBlocking().exchange(request, String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNPROCESSABLE_ENTITY
        e.response.getBody(String).orElse("").contains("Unknown multipart variable path: variables.input.file.name")
        executionInput == null
    }

    void "test additional headers and cookies"() {
        given:
        String body = "{ testHeaders }"

        when:
        HttpResponse httpResponse = graphQLClient.postWithResponse(body)

        then:
        httpResponse.status() == HttpStatus.OK
        httpResponse.body().getSpecification()["data"] == "bar"
        httpResponse.header("X-Foo") == "bar"
        httpResponse.header("set-cookie") == "foo=bar"

        and:
        executionInputs.size() == 1
    }

    void "test get accepts application wildcard accept header"() {
        given:
        String query = "{ foo }"

        when:
        HttpResponse<GraphQLResponseBody> response = graphQLClient.getWithResponse(query, null, null, 'application/*')

        then:
        response.status() == HttpStatus.OK
        response.contentType.get() == MediaType.APPLICATION_JSON_TYPE
        response.body().getSpecification()["data"] == "bar"
    }

    void "test post accepts application wildcard accept header"() {
        given:
        GraphQLRequestBody body = new GraphQLRequestBody()
        body.query = "{ foo }"

        when:
        HttpResponse<GraphQLResponseBody> response = graphQLClient.postJsonWithAccept(body, 'application/*')

        then:
        response.status() == HttpStatus.OK
        response.contentType.get() == MediaType.APPLICATION_JSON_TYPE
        response.body().getSpecification()["data"] == "bar"
    }

    void "test post with malformed application json body returns bad request"() {
        when:
        graphQLClient.postMalformedJson('Bad request')

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
    }

    void "test get with malformed variables returns bad request"() {
        when:
        graphQLClient.get('{ foo }', null, '{invalid json}')

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
    }

    void "test post with malformed variables returns bad request"() {
        when:
        postWithQueryParameters('{ foo }', null, '{invalid json}')

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
    }

    void "test get rejects a mutation with 405 and an Allow header"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.GET(graphQLUri("mutation { foo }", null, null)), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.METHOD_NOT_ALLOWED
        e.response.header(HttpHeaders.ALLOW) == "POST"
        e.response.getBody(Map).get().errors[0].message.contains("POST")

        and: "the mutation is not executed"
        executionInputs.isEmpty()
    }

    void "test get rejects a subscription"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.GET(graphQLUri("subscription { foo }", null, null)), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.METHOD_NOT_ALLOWED
        executionInputs.isEmpty()
    }

    void "test get rejects a mutation selected by operation name"() {
        given:
        String document = "query read { foo } mutation write { foo }"

        when:
        httpClient.toBlocking().exchange(HttpRequest.GET(graphQLUri(document, "write", null)), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.METHOD_NOT_ALLOWED
        executionInputs.isEmpty()
    }

    void "test get executes a query selected by operation name from a document with a mutation"() {
        given:
        String document = "query read { foo } mutation write { foo }"

        when:
        GraphQLResponseBody response = graphQLClient.get(document, "read", null)

        then:
        response.getSpecification()["data"] == "bar"
        executionInput.operationName == "read"
    }

    void "test get reports a document that does not parse without executing it"() {
        when:
        GraphQLResponseBody response = graphQLClient.get("{ foo", null, null)

        then:
        (response.getSpecification()["errors"] as List)[0]["message"].toString().contains("Invalid syntax")
        executionInputs.isEmpty()
    }

    void "test get rejects a document with a mutation when the operation is #description"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.GET(graphQLUri(document, operationName, null)), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.METHOD_NOT_ALLOWED
        executionInputs.isEmpty()

        where:
        description                  | document                                  | operationName
        "not named"                  | "query read { foo } mutation write { foo }" | null
        "not in the document"        | "query read { foo } mutation write { foo }" | "other"
        "named twice"                | "query same { foo } mutation same { foo }"  | "same"
        "anonymous with a mutation"  | "{ foo } mutation write { foo }"           | null
    }

    void "test get rejects a mutation that the execution input customizer puts in place of a query: #description"() {
        given:
        restartServer(["spec.persisted-queries": true])

        when:
        httpClient.toBlocking().exchange(HttpRequest.GET(graphQLUri(document, operationName, null)), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.METHOD_NOT_ALLOWED
        e.response.header(HttpHeaders.ALLOW) == "POST"
        e.response.getBody(Map).get().errors[0].message.contains("POST")

        and: "the customized document is not executed"
        executionInputs.isEmpty()

        where:
        description                     | document                                    | operationName
        "a mutation"                    | "{ persistedMutation }"                     | null
        "a subscription"                | "{ persistedSubscription }"                 | null
        "a mutation by operation name"  | "query read { foo } mutation write { foo }" | "read"
    }

    void "test get executes a query that the execution input customizer puts in place of a query"() {
        given:
        restartServer(["spec.persisted-queries": true])

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(HttpRequest.GET(graphQLUri("{ persistedQuery }", null, null)), String)

        then:
        response.status == HttpStatus.OK
        executionInputs.size() == 1
        executionInput.query == "query persisted { foo }"
        executionInput.operationName == "persisted"
    }

    void "test get reports a customized document that does not parse without executing it"() {
        given:
        restartServer(["spec.persisted-queries": true])

        when:
        GraphQLResponseBody response = embeddedServer.applicationContext.getBean(GraphQLControllerClient).get("{ persistedInvalid }", null, null)

        then:
        (response.getSpecification()["errors"] as List)[0]["message"].toString().contains("Invalid syntax")
        executionInputs.isEmpty()
    }

    void "test post executes a mutation that the execution input customizer puts in place of a query"() {
        given:
        restartServer(["spec.persisted-queries": true])

        when:
        HttpResponse<String> response = httpClient.toBlocking().exchange(
                HttpRequest.POST("/graphql", '{"query":"{ persistedMutation }"}').contentType(MediaType.APPLICATION_JSON_TYPE), String)

        then:
        response.status == HttpStatus.OK
        executionInputs.size() == 1
        executionInput.query == "mutation persisted { foo }"
    }

    void "test get executes a document of queries without an operation name"() {
        when:
        GraphQLResponseBody response = graphQLClient.get("query a { foo } query b { foo }", null, null)

        then: "whatever GraphQL Java selects is a query"
        response.getSpecification()["data"] == "bar"
        executionInputs.size() == 1
    }

    void "test preflight headers other than the known ones are rejected: #header"() {
        when:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLControllerSpec.simpleName, "graphql.http.multipart.preflight-headers": header])
        context.getBean(GraphQLHttpConfiguration)

        then:
        Exception e = thrown()
        rootCause(e).message.contains("preflight")

        cleanup:
        context?.close()

        where:
        header << ["Content-Type", "origin", "Authorization", "Sec-Fetch-Site", "X-Requested-With", "X-Forwarded-For", " "]
    }

    void "test preflight headers can be narrowed and are stored in canonical form"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLControllerSpec.simpleName,
                "graphql.http.multipart.preflight-headers": [" apollo-require-preflight ", "Apollo-Require-Preflight"]])

        expect:
        context.getBean(GraphQLHttpConfiguration).multipart.preflightHeaders == ["Apollo-Require-Preflight"]

        cleanup:
        context.close()
    }

    void "test post with multipart form data body and a narrowed list of preflight headers"() {
        given:
        restartServer(["graphql.http.multipart.preflight-headers": [" apollo-require-preflight "]])

        when: "a header that is no longer listed is sent"
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", uploadBody())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true"), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST

        when: "the listed header is sent"
        GraphQLResponseBody response = httpClient.toBlocking().retrieve(HttpRequest.POST("/graphql", uploadBody())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("Apollo-Require-Preflight", "true"), GraphQLResponseBody)

        then:
        response.getSpecification()["data"] == "bar"
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e
        while (cause.cause != null && cause.cause != cause) {
            cause = cause.cause
        }
        return cause
    }

    void "test post with query parameter and no content type is rejected"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.POST(graphQLUri("mutation { foo }", null, null), null), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNSUPPORTED_MEDIA_TYPE
        executionInputs.isEmpty()
    }

    void "test post with query parameter and a #contentType body is rejected"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.POST(graphQLUri("mutation { foo }", null, null), "a=b")
                .contentType(contentType), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNSUPPORTED_MEDIA_TYPE
        executionInputs.isEmpty()

        where:
        contentType << [MediaType.APPLICATION_FORM_URLENCODED, MediaType.TEXT_PLAIN]
    }

    void "test post with a text/plain body is rejected"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", '{"query":"mutation { foo }"}')
                .contentType(MediaType.TEXT_PLAIN_TYPE), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNSUPPORTED_MEDIA_TYPE
        executionInputs.isEmpty()
    }

    void "test post with multipart form data body requires a preflight header"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", uploadBody())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
        executionInputs.isEmpty()
    }

    void "test post with multipart form data body accepts the #header header"() {
        when:
        GraphQLResponseBody response = httpClient.toBlocking().retrieve(HttpRequest.POST("/graphql", uploadBody())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header(header, "upload"), GraphQLResponseBody)

        then:
        response.getSpecification()["data"] == "bar"
        executionInputs.size() == 1

        where:
        header << ["GraphQL-Require-Preflight", "Apollo-Require-Preflight", "X-Apollo-Operation-Name"]
    }

    void "test post with multipart form data body without a preflight header when the check is disabled"() {
        given:
        restartServer(["graphql.http.multipart.require-preflight-header": false])

        when:
        GraphQLResponseBody response = httpClient.toBlocking().retrieve(HttpRequest.POST("/graphql", uploadBody())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE), GraphQLResponseBody)

        then:
        response.getSpecification()["data"] == "bar"
    }

    void "test post with multipart form data body when multipart is disabled"() {
        given:
        restartServer(["graphql.http.multipart.enabled": false])

        when:
        httpClient.toBlocking().exchange(HttpRequest.POST("/graphql", uploadBody())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true"), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.UNSUPPORTED_MEDIA_TYPE
        executionInputs.isEmpty()
    }

    void "test post with application/json batch body at the maximum size"() {
        when:
        HttpResponse<List<GraphQLResponseBody>> response = httpClient.toBlocking().exchange(
                HttpRequest.POST("/graphql", batchBody(10)).contentType(APPLICATION_JSON),
                Argument.listOf(GraphQLResponseBody))

        then:
        response.status() == HttpStatus.OK
        response.body().size() == 10
        executionInputs.size() == 10
    }

    void "test post with application/json batch body over the maximum size"() {
        when:
        httpClient.toBlocking().exchange(
                HttpRequest.POST("/graphql", batchBody(11)).contentType(APPLICATION_JSON), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
        executionInputs.isEmpty()
    }

    void "test post with application/json batch body and a configured maximum size"() {
        given:
        restartServer(["graphql.http.batching.max-size": 2])

        when:
        httpClient.toBlocking().exchange(
                HttpRequest.POST("/graphql", batchBody(3)).contentType(APPLICATION_JSON), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
        executionInputs.isEmpty()
    }

    void "test post with application/json batch body when batching is disabled"() {
        given:
        restartServer(["graphql.http.batching.enabled": false])

        when:
        httpClient.toBlocking().exchange(
                HttpRequest.POST("/graphql", batchBody(1)).contentType(APPLICATION_JSON), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.BAD_REQUEST
        executionInputs.isEmpty()
    }

    private GraphQLResponseBody postWithQueryParameters(String query, @Nullable String operationName, @Nullable String variables) {
        return httpClient.toBlocking().retrieve(
                HttpRequest.POST(graphQLUri(query, operationName, variables), "").contentType(APPLICATION_GRAPHQL),
                GraphQLResponseBody)
    }

    private static URI graphQLUri(String query, @Nullable String operationName, @Nullable String variables) {
        UriBuilder builder = UriBuilder.of("/graphql").queryParam("query", query)
        if (operationName != null) {
            builder.queryParam("operationName", operationName)
        }
        if (variables != null) {
            builder.queryParam("variables", variables)
        }
        return builder.build()
    }

    private static MultipartBody uploadBody() {
        return MultipartBody.builder()
                .addPart("operations", '{"query":"mutation ($input: UploadInput!) { upload(input: $input) }","variables":{"input":{"files":[null]}}}')
                .addPart("map", '{"0":["variables.input.files.0"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "file-body".bytes)
                .build()
    }

    private static String batchBody(int size) {
        return "[" + (1..size).collect { '{"query":"{ foo }"}' }.join(",") + "]"
    }

    private void restartServer(Map<String, Object> properties) {
        httpClient.close()
        embeddedServer.close()
        embeddedServer = ApplicationContext.run(
                EmbeddedServer,
                ["spec.name": GraphQLControllerSpec.simpleName] + properties,
                Environment.TEST)
        httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.getURL())
    }

}
