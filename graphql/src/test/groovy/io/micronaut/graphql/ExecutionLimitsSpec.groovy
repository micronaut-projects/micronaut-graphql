package io.micronaut.graphql

import graphql.ErrorType
import graphql.ExecutionResult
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
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.TimeUnit

class ExecutionLimitsSpec extends Specification {

    @AutoCleanup
    ApplicationContext context

    void "a document longer than the maximum length is not parsed"() {
        given:
        start(["graphql.execution.limits.max-document-length": "20"])

        when: "the document would not even parse"
        ExecutionResult result = execute("{ items { name " + " ".repeat(20))

        then: "it is refused for its length, before it is parsed"
        !result.dataPresent
        result.errors*.message == ["The document is longer than the maximum of 20 characters"]
        result.errors*.errorType == [GraphQLErrorType.BAD_REQUEST]

        when:
        ExecutionResult shorter = execute("{ items { name } }")

        then:
        shorter.errors.isEmpty()
    }

    void "the errors beyond the maximum number are replaced with one that says how many were dropped"() {
        given:
        start(["graphql.execution.limits.max-errors": "3"])

        when: "ten fields fail"
        ExecutionResult result = execute("{ items { broken } }")

        then:
        result.errors.size() == 4
        result.errors[0..2]*.errorType == [GraphQLErrorType.INTERNAL_ERROR] * 3
        result.errors[3].errorType == GraphQLErrorType.TOO_MANY_ERRORS
        result.errors[3].message == "7 more errors were dropped: a result reports at most 3"
        result.errors[3].extensions.droppedErrors == 7
        result.data.items.size() == 10
    }

    void "the errors of a document that fails validation are limited too"() {
        given:
        start(["graphql.execution.limits.max-errors": "2"])

        when:
        ExecutionResult result = execute("{ x1 x2 x3 x4 }")

        then:
        result.errors.size() == 3
        result.errors[0..1]*.errorType == [ErrorType.ValidationError] * 2
        result.errors[2].extensions.droppedErrors == 2
    }

    void "limits set to zero are disabled"() {
        given:
        start(["graphql.execution.limits.max-depth"          : "0",
               "graphql.execution.limits.max-complexity"     : "0",
               "graphql.execution.limits.max-tokens"         : "0",
               "graphql.execution.limits.max-document-length": "0",
               "graphql.execution.limits.max-errors"         : "0"])

        when: "a deep and complex document, longer than the defaults allow, whose fields fail"
        String document = "{ " + (1..20).collect { "a${it}: items { broken child { child { child { child { name } } } } }" }.join(" ") + " }"
        ExecutionResult result = execute(document + " ".repeat(GraphQLExecutionConfiguration.LimitsConfiguration.DEFAULT_MAX_DOCUMENT_LENGTH))

        then: "it is executed, and every error is reported"
        result.errors.size() == 200
        result.errors.every { it.errorType == GraphQLErrorType.INTERNAL_ERROR }
    }

    void "the default limits apply"() {
        given:
        start([:])

        when:
        ExecutionResult tooDeep = execute("{ items { " + "child { " * 15 + "name" + " }" * 16 + " }")
        ExecutionResult tooLong = execute("{ items { name } }" + " ".repeat(GraphQLExecutionConfiguration.LimitsConfiguration.DEFAULT_MAX_DOCUMENT_LENGTH))
        ExecutionResult manyErrors = execute("{ " + (1..20).collect { "a${it}: items { broken }" }.join(" ") + " }")

        then:
        tooDeep.errors[0].message.contains("depth")
        tooLong.errors*.errorType == [GraphQLErrorType.BAD_REQUEST]
        manyErrors.errors.size() == GraphQLExecutionConfiguration.LimitsConfiguration.DEFAULT_MAX_ERRORS + 1
    }

    private void start(Map<String, Object> properties) {
        context = ApplicationContext.run(["spec.name": ExecutionLimitsSpec.simpleName] + properties)
    }

    private ExecutionResult execute(String document) {
        return context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(document).build()).toCompletableFuture().get(10, TimeUnit.SECONDS)
    }

    @Factory
    @Requires(property = "spec.name", value = "ExecutionLimitsSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                type Query { items: [Item] }
                type Item { name: String, broken: String, child: Item }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("items", { (1..10).collect { [name: "item${it}"] } } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Item")
                            .dataFetcher("broken", { throw new IllegalStateException("broken") } as DataFetcher)
                            .dataFetcher("child", { [name: "child"] } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
