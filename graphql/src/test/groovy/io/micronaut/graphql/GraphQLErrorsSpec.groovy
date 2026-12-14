package io.micronaut.graphql

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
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
import org.slf4j.LoggerFactory
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.TimeUnit

class GraphQLErrorsSpec extends Specification {

    @AutoCleanup
    ApplicationContext context

    void "a masked error has the id that its exception was logged with"() {
        given:
        start()
        Logger logger = (Logger) LoggerFactory.getLogger(GraphQLErrorMapper)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when:
        ExecutionResult result = execute("{ failing }")

        then: "the client gets the id, and not the message"
        result.errors.size() == 1
        result.errors[0].message == "Internal server error"
        String errorId = result.errors[0].extensions.errorId
        errorId ==~ /[0-9a-f-]{36}/
        result.toSpecification().errors[0].extensions == [errorId: errorId, classification: "INTERNAL_ERROR"]

        and: "the log has the id, with the exception"
        ILoggingEvent event = appender.list.find { it.formattedMessage.contains(errorId) }
        event != null
        event.throwableProxy.message == "secret detail"

        when: "another error is masked"
        String otherId = execute("{ failing }").errors[0].extensions.errorId

        then: "it has an id of its own"
        otherId != errorId

        cleanup:
        logger.detachAppender(appender)
    }

    private void start(Map<String, Object> properties = [:]) {
        context = ApplicationContext.run(["spec.name": GraphQLErrorsSpec.simpleName] + properties)
    }

    private ExecutionResult execute(String document) {
        return context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(document).build()).toCompletableFuture().get(10, TimeUnit.SECONDS)
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLErrorsSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                type Query { failing: String }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("failing", { throw new IllegalStateException("secret detail") } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
