package io.micronaut.graphql

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.schema.DataFetcher
import graphql.schema.GraphQLSchema
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import graphql.schema.visibility.BlockedFields
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.TimeUnit

/**
 * An instrumentation may execute a request against another schema than that of the GraphQL bean,
 * which GraphQL Java validates the document against: the document cache keys a document by the
 * schema it was validated against.
 */
class DocumentCacheSchemaSpec extends Specification {

    @AutoCleanup
    ApplicationContext context

    void "a document is validated against the schema that the instrumentation selects for each request: #restriction"() {
        given:
        context = ApplicationContext.run(["spec.name": DocumentCacheSchemaSpec.simpleName, "spec.restriction": restriction])
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when: "a request against the full schema sends the document"
        ExecutionResult full = execute(executor, false)

        then:
        full.errors.isEmpty()
        full.data == [secret: "s3cr3t", open: "hello"]

        when: "a request against the restricted schema sends the same document"
        ExecutionResult restricted = execute(executor, true)

        then: "it is validated against the restricted schema"
        restricted.errors*.message.any { it.contains("secret") }
        !restricted.isDataPresent()

        when: "both send it again"
        ExecutionResult fullAgain = execute(executor, false)
        ExecutionResult restrictedAgain = execute(executor, true)

        then: "each is still validated against its own schema"
        fullAgain.data == [secret: "s3cr3t", open: "hello"]
        restrictedAgain.errors*.message.any { it.contains("secret") }
        !restrictedAgain.isDataPresent()

        and: "the document validated against the full schema is cached"
        (context.getBean(GraphQL).preparsedDocumentProvider as CachingPreparsedDocumentProvider).size() == 1

        where:
        restriction << ["schema", "visibility"]
    }

    private static ExecutionResult execute(GraphQLExecutor executor, boolean restricted) {
        GraphQLRequest request = GraphQLRequest.builder("{ secret open }").extensions([restricted: restricted]).build()
        return executor.execute(request).toCompletableFuture().get(5, TimeUnit.SECONDS)
    }

    /**
     * Executes a request whose extensions say it is restricted against the restricted schema.
     */
    static class RestrictingInstrumentation extends SimplePerformantInstrumentation {
        private final GraphQLSchema restricted

        RestrictingInstrumentation(GraphQLSchema restricted) {
            this.restricted = restricted
        }

        @Override
        GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters, InstrumentationState state) {
            return parameters.executionInput.extensions?.restricted ? restricted : schema
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "DocumentCacheSchemaSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL(@Property(name = "spec.restriction") String restriction) {
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("secret", { "s3cr3t" } as DataFetcher)
                            .dataFetcher("open", { "hello" } as DataFetcher))
                    .build()
            GraphQLSchema full = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { secret: String, open: String }"), wiring)
            GraphQLSchema restricted
            if (restriction == "schema") {
                restricted = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { open: String }"), wiring)
            } else {
                restricted = full.transform { builder ->
                    builder.codeRegistry(full.codeRegistry.transform { codeRegistry ->
                        codeRegistry.fieldVisibility(BlockedFields.newBlock().addPattern("Query.secret").build())
                    })
                }
            }
            return GraphQL.newGraphQL(full).instrumentation(new RestrictingInstrumentation(restricted)).build()
        }
    }
}
