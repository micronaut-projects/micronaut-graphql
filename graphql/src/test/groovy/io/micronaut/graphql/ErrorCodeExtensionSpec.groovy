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

import graphql.ErrorType
import graphql.ExecutionResult
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.json.JsonMapper
import jakarta.inject.Singleton
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

class ErrorCodeExtensionSpec extends Specification {

    static final String SPEC = "ErrorCodeExtensionSpec"

    void "extensions.code is omitted by default"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when:
        ExecutionResult internalError = executor.execute(GraphQLRequest.builder("{ boom }").build())
            .toCompletableFuture().join()
        ExecutionResult validationError = executor.execute(GraphQLRequest.builder("{ doesNotExist }").build())
            .toCompletableFuture().join()

        then:
        internalError.errors[0].errorType == GraphQLErrorType.INTERNAL_ERROR
        !internalError.errors[0].extensions.containsKey("code")
        validationError.errors[0].errorType == ErrorType.ValidationError
        validationError.errors[0].extensions == null || !validationError.errors[0].extensions.containsKey("code")

        cleanup:
        context.close()
    }

    void "code-extension mirrors error classification without overwriting existing code"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.execution.errors.code-extension": "true",
            "graphql.execution.limits.max-document-length": 50
        ])
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when:
        ExecutionResult internalError = executor.execute(GraphQLRequest.builder("{ boom }").build())
            .toCompletableFuture().join()
        ExecutionResult validationError = executor.execute(GraphQLRequest.builder("{ doesNotExist }").build())
            .toCompletableFuture().join()
        ExecutionResult tooLong = executor.execute(GraphQLRequest.builder("{ " + "a".repeat(60) + " }").build())
            .toCompletableFuture().join()
        ExecutionResult customCode = executor.execute(GraphQLRequest.builder("{ customCoded }").build())
            .toCompletableFuture().join()

        then:
        internalError.errors[0].errorType == GraphQLErrorType.INTERNAL_ERROR
        internalError.errors[0].extensions["code"] == "INTERNAL_ERROR"
        internalError.errors[0].extensions["errorId"] != null
        validationError.errors[0].extensions["code"] == "ValidationError"
        tooLong.errors[0].extensions["code"] == "BAD_REQUEST"
        customCode.errors[0].extensions["code"] == "MY_DOMAIN_CODE"

        cleanup:
        context.close()
    }

    void "code-extension mirrors the classification of the errors an interceptor answers with: #description"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.execution.errors.code-extension": "true",
            "graphql.persisted-documents.enabled": "true"
        ] + properties)

        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(request).toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.errors*.extensions*.get("code") == [code]

        cleanup:
        context.close()

        where:
        description                       | code                           | properties | request
        "an unknown document identifier"  | "PERSISTED_DOCUMENT_NOT_FOUND" | [:]        | GraphQLRequest.builder("").documentId("nope").build()
        "both a document and an id"       | "BAD_REQUEST"                  | [:]        | GraphQLRequest.builder("{ ok }").documentId("nope").build()
        "a document that is not trusted"  | "PERSISTED_DOCUMENT_REQUIRED"  | ["graphql.persisted-documents.trusted-only": "true"] | GraphQLRequest.builder("{ ok }").build()
        "a hash that is not registered"   | "PERSISTED_QUERY_NOT_FOUND"    | [:]        | GraphQLRequest.builder("").extensions([persistedQuery: [version: 1, sha256Hash: "a" * 64]]).build()
        "an interceptor of the application" | "FORBIDDEN"                  | [:]        | GraphQLRequest.builder("{ ok }").extensions([refuse: "Go away"]).build()
        "an interceptor, for a client that accepts incremental delivery" | "FORBIDDEN" | ["graphql.execution.incremental.enabled": "true"] | GraphQLRequest.builder("{ ok }").extensions([refuse: "Go away"]).incrementalDelivery(true).build()
    }

    void "an error of an interceptor that has no message, which an error with a code needs, stays as it is"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.execution.errors.code-extension": "true"
        ])

        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ ok }").extensions([refuse: null]).build())
            .toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.errors.size() == 1
        result.errors[0] instanceof Refusal

        cleanup:
        context.close()
    }

    void "an error of an interceptor that cannot be read fails the request, which completes"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.execution.errors.code-extension": "true"
        ])

        when:
        context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ ok }").extensions([refuse: "unreadable"]).build())
            .toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        thrown(ExecutionException)

        cleanup:
        context.close()
    }

    void "execution-timeout-status and execution-rejected-status override default HTTP statuses"() {
        given:
        GraphQLHttpConfiguration httpConfig = new GraphQLHttpConfiguration()
        httpConfig.setExecutionTimeoutStatus(504)
        httpConfig.setExecutionRejectedStatus(503)
        GraphQLHttpStatusMapper mapper = new GraphQLHttpStatusMapper(
            new JacksonGraphQLJsonSerializer(JsonMapper.createDefault()),
            httpConfig,
            new GraphQLExecutionConfiguration())
        ExecutionResult timeoutResult = GraphQLErrorMapper.notExecuted(GraphQLErrorType.TIMEOUT, "timed out")

        when:
        int timeoutStatus = mapper.status(timeoutResult, GraphQLRequest.builder("{ ok }").build(),
            MediaType.of(GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON))
        def rejectedResponse = mapper.failed(HttpResponse.serverError(), new RejectedExecutionException("busy"))

        then:
        timeoutStatus == 504
        rejectedResponse.code() == 503
    }

    void "invalid execution status codes fail fast"() {
        given:
        GraphQLHttpConfiguration httpConfig = new GraphQLHttpConfiguration()

        when:
        httpConfig.setExecutionTimeoutStatus(204)

        then:
        thrown(ConfigurationException)

        when:
        httpConfig.setExecutionRejectedStatus(99)

        then:
        thrown(ConfigurationException)
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query {
                    boom: String
                    customCoded: String
                    ok: String
                }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        String boom() {
            throw new IllegalStateException("secret failure")
        }

        @Query
        String customCoded() {
            throw new CustomGraphQLError()
        }

        @Query
        String ok() {
            return "ok"
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class RefusingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            if (!request.extensions.containsKey("refuse")) {
                return chain.proceed(request)
            }
            return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult()
                .addError(new Refusal(request.extensions.get("refuse") as String)).build())
        }
    }

    static final class Refusal implements graphql.GraphQLError {
        final String message

        Refusal(String message) {
            this.message = message
        }

        @Override
        String getMessage() {
            return message
        }

        @Override
        List<graphql.language.SourceLocation> getLocations() {
            return List.of()
        }

        @Override
        Map<String, Object> getExtensions() {
            if (message == "unreadable") {
                throw new IllegalStateException("no extensions")
            }
            return null
        }

        @Override
        graphql.ErrorClassification getErrorType() {
            return GraphQLErrorType.FORBIDDEN
        }
    }

    static final class CustomGraphQLError extends RuntimeException implements graphql.GraphQLError {
        @Override
        String getMessage() {
            return "custom"
        }

        @Override
        List<graphql.language.SourceLocation> getLocations() {
            return List.of()
        }

        @Override
        graphql.ErrorClassification getErrorType() {
            return GraphQLErrorType.BAD_REQUEST
        }

        @Override
        Map<String, Object> getExtensions() {
            return Map.of("code", "MY_DOMAIN_CODE")
        }
    }
}
