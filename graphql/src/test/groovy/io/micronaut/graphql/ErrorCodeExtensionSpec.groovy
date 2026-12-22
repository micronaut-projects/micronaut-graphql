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

import java.util.concurrent.RejectedExecutionException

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
