package io.micronaut.graphql

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.analysis.MaxQueryDepthInstrumentation
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.DocumentAndVariables
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.execution.instrumentation.tracing.TracingInstrumentation
import graphql.execution.preparsed.NoOpPreparsedDocumentProvider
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

/**
 * GraphQL Java instruments the document and the variables of a request only when it parses the
 * document, so the document cache must not skip an instrumentation that changes them.
 */
class DocumentCacheInstrumentationSpec extends Specification {

    @AutoCleanup
    ApplicationContext context

    void "an instrumentation that changes the variables applies to a document sent again"() {
        given:
        context = ApplicationContext.run(["spec.name": DocumentCacheInstrumentationSpec.simpleName])
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when: "the same document is sent twice"
        List<ExecutionResult> results = (1..2).collect {
            GraphQLRequest request = GraphQLRequest.builder('query($n: Int!) { echo(n: $n) }').variables([n: 7]).build()
            executor.execute(request).toCompletableFuture().get(5, TimeUnit.SECONDS)
        }

        then: "the instrumentation changed the variables of both"
        results*.errors == [[], []]
        results*.data == [[echo: 70], [echo: 70]]

        and: "the documents were not cached"
        context.getBean(GraphQL).preparsedDocumentProvider == NoOpPreparsedDocumentProvider.INSTANCE
    }

    void "an instrumentation that changes the document or the variables is found, even in a chain: #description"() {
        expect:
        GraphQLBeanCreatedEventListener.instrumentsDocumentAndVariables(instrumentation) == expected

        where:
        description                       | instrumentation                                                                                   | expected
        "none"                            | SimplePerformantInstrumentation.INSTANCE                                                          | false
        "a depth limit"                   | new MaxQueryDepthInstrumentation(3)                                                               | false
        "tracing"                         | new TracingInstrumentation()                                                                      | false
        "one that changes the variables"  | new TimesTenInstrumentation()                                                                     | true
        "a chain without one"             | new ChainedInstrumentation([new MaxQueryDepthInstrumentation(3), new TracingInstrumentation()])   | false
        "a chain in a chain with one"     | new ChainedInstrumentation([new ChainedInstrumentation([new TimesTenInstrumentation()] as List<Instrumentation>)] as List<Instrumentation>) | true
    }

    void "a native image registers the lookup that finds an instrumentation that changes the document or the variables"() {
        given:
        Properties properties = new Properties()
        getClass().getResourceAsStream("/META-INF/native-image/io.micronaut.graphql/micronaut-graphql/native-image.properties").withCloseable {
            properties.load(it)
        }
        List<String> featureNames = properties.getProperty("Args").find(/--features=(\S+)/) { all, names -> names }.split(",")

        expect: "the feature that registers it is declared"
        InstrumentationMetadataFeature.name in featureNames
        featureNames.every { org.graalvm.nativeimage.hosted.Feature.isAssignableFrom(Class.forName(it)) }

        and: "it registers the lookup that the listener makes"
        GraphQLBeanCreatedEventListener.instrumentDocumentAndVariablesMethod(TimesTenInstrumentation).declaringClass == TimesTenInstrumentation
        GraphQLBeanCreatedEventListener.instrumentDocumentAndVariablesMethod(MaxQueryDepthInstrumentation).declaringClass == SimplePerformantInstrumentation
    }

    /**
     * Multiplies the variable "n" by ten.
     */
    static class TimesTenInstrumentation extends SimplePerformantInstrumentation {
        @Override
        DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables documentAndVariables,
                                                            InstrumentationExecutionParameters parameters,
                                                            InstrumentationState state) {
            Map<String, Object> variables = new HashMap<>(documentAndVariables.variables)
            if (variables.n != null) {
                variables.n = (variables.n as int) * 10
            }
            return DocumentAndVariables.newDocumentAndVariables()
                    .document(documentAndVariables.document)
                    .variables(variables)
                    .build()
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "DocumentCacheInstrumentationSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("type Query { echo(n: Int!): Int }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("echo", { env -> env.getArgument("n") } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring))
                    .instrumentation(new TimesTenInstrumentation())
                    .build()
        }
    }
}
