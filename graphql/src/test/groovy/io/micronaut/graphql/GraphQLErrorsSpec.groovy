package io.micronaut.graphql

import io.micronaut.graphql.annotation.GraphQLError
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import graphql.ErrorType
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.AbortExecutionException
import graphql.incremental.IncrementalExecutionResult
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Value
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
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
        event.formattedMessage == "Exception while fetching data ([failing]) [errorId=$errorId]: secret detail"
        event.throwableProxy.message == "secret detail"

        when: "another error is masked"
        String otherId = execute("{ failing }").errors[0].extensions.errorId

        then: "it has an id of its own"
        otherId != errorId

        cleanup:
        logger.detachAppender(appender)
    }

    void "the exception handler of the most specific type handles an exception: #field"() {
        given:
        start(["spec.handlers": true])

        when:
        ExecutionResult result = execute("{ ${field} }")

        then:
        result.errors*.message == [message]
        result.errors[0].path == [field]
        result.errors[0].locations*.line == [1]

        where:
        field          | message
        "notFound"     | "No such book: 1"                      // BookNotFoundException
        "skipped"      | "Book error: skip"                     // its handler leaves it, to the BookException one
        "bookError"    | "Book error: broken"                   // BookException
        "failing"      | "Runtime: secret detail"               // RuntimeException, ahead of the resolver
        "unsupported"  | "Unsupported, first"                   // two handlers of one type, in order
        "waited"       | "No such book: 2"                      // the cause of the ExecutionException of Future.get()
    }

    void "a resolver handles what no exception handler does"() {
        given:
        start(["spec.handlers": true])

        when:
        ExecutionResult result = execute("{ checked }")

        then:
        result.errors*.message == ["Resolved: checked"]
    }

    void "the message of an exception that Future.get() wraps is shown or hidden by its own type"() {
        given:
        start(["graphql.execution.errors.show-messages-for": [shown.name]])

        expect:
        execute("{ waited }").errors*.message == [message]

        where:
        shown                 | message
        BookNotFoundException | "2"
        ExecutionException    | "Internal server error"
    }

    void "a @GraphQLError method handles the exceptions of its parameter's type: #field"() {
        given:
        start(["spec.methods": true])

        when:
        ExecutionResult result = execute(document)

        then:
        result.errors*.message == messages
        result.errors.every { it.path != null }

        where:
        field         | document                     | messages
        "notFound"    | "{ notFound }"               | ["No book 1 for notFound"]           // with the environment
        "argument"    | '{ argument(id: "42") }'     | ["No book 42 for argument"]          // the environment's arguments
        "bookError"   | "{ bookError }"              | ["Book error: broken", "at [bookError]"] // a list, with the error GraphQL Java made
        "skipped"     | "{ skipped }"                | ["Book error: skip", "at [skipped]"] // a method that returns null leaves it
        "unsupported" | "{ unsupported }"            | ["Internal server error"]            // no method of its type
    }

    void "a @GraphQLError method of a more specific type wins over an exception handler, and the other way round"() {
        given:
        start(["spec.methods": true, "spec.fallback": true])

        expect: "the method of BookNotFoundException wins over the handler of RuntimeException"
        execute("{ notFound }").errors*.message == ["No book 1 for notFound"]

        and: "the handler of RuntimeException handles what no method does"
        execute("{ unsupported }").errors*.message == ["Fallback"]
    }

    void "a @GraphQLError method with an invalid signature fails the startup"() {
        when:
        start(["spec.invalid": true])

        then:
        Exception e = thrown()
        (e.cause ?: e).message.contains("@GraphQLError method")
    }

    void "a @GraphQLError method that returns a collection of another type than errors fails the startup"() {
        when:
        start(["spec.strings": true])

        then:
        Exception e = thrown()
        (e.cause ?: e).message.contains("InvalidListErrors.strings is invalid")
        (e.cause ?: e).message.contains("not a collection of java.lang.String")
    }

    void "a @GraphQLError method that returns a raw collection holding something other than errors fails the field's error mapping"() {
        given:
        start(["spec.raw": true])

        when:
        execute("{ notFound }")

        then: "the failure is reported, not silently dropped"
        ExecutionException e = thrown()
        e.cause instanceof IllegalStateException
        e.cause.message.contains("RawListErrors.raw returned a java.lang.String among its errors")

        and: "a raw collection of errors is accepted"
        execute("{ bookError }").errors*.message == ["Raw: broken"]
    }

    void "an error that a handler gives a path or locations is filled in with the other: #field"() {
        given:
        start(["spec.located": true])

        when:
        ExecutionResult result = execute("{\n  ${field}\n}")

        then: "the error keeps what the handler set, and identifies the failed field with the rest"
        result.errors.size() == 1
        result.errors[0].message == message
        result.errors[0].path == path
        result.errors[0].locations.collect { [it.line, it.column] } == locations

        where:
        field       | message           | path            | locations
        "notFound"  | "located only"    | ["notFound"]    | [[7, 9]]  // the handler's location, the field's path
        "bookError" | "with path only"  | ["custom"]      | [[2, 3]]  // the handler's path, the field's location
    }

    void "an error of a deferred fragment that a handler gives a path or locations is filled in with the other: #field"() {
        given:
        start(["spec.located": true, "graphql.execution.incremental.enabled": true])

        when:
        IncrementalExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("{\n  ... @defer {\n    ${field}\n  }\n}").incrementalDelivery(true).build())
                .toCompletableFuture().get(10, TimeUnit.SECONDS) as IncrementalExecutionResult
        List<Map> payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(5))*.toSpecification()
        List<Map> errors = payloads.collectMany { it.incremental ?: [] }.collectMany { it.errors ?: [] }

        then: "the error keeps what the handler set, and identifies the failed field with the rest"
        errors.size() == 1
        errors[0].message == message
        errors[0].path == path
        errors[0].locations == locations

        where:
        field       | message          | path         | locations
        "notFound"  | "located only"   | ["notFound"] | [[line: 7, column: 9]] // the handler's location, the field's path
        "bookError" | "with path only" | ["custom"]   | [[line: 3, column: 5]] // the handler's path, the field's location
    }

    void "an exception that is an error without a message or a type keeps the data of the other fields: #field"() {
        given:
        start(properties)
        Logger logger = (Logger) LoggerFactory.getLogger(GraphQLErrorMapper)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when:
        ExecutionResult result = execute("{ ok ${field} }")

        then:
        result.data == [ok: "ok", (field): null]
        result.errors.size() == 1
        result.errors[0].message == message
        result.errors[0].path == path
        result.errors[0].errorType == type

        and: "an error that says nothing of its cause is logged, with the id that it is reported with, beside its own extensions"
        List<ILoggingEvent> logged = appender.list.findAll { it.throwableProxy != null }
        logged.size() == (message == "Internal server error" ? 1 : 0)
        logged.every { it.formattedMessage.contains(result.errors[0].extensions.errorId as String) }
        logged.every { it.throwableProxy.className == exception.name }
        (result.errors[0].extensions?.findAll { it.key != "errorId" } ?: [:]) == extensions

        cleanup:
        logger.detachAppender(appender)

        where:
        field       | properties                | exception               | message                 | type                                | extensions | path
        "aborted"   | [:]                       | AbortExecutionException | "Internal server error" | ErrorType.ExecutionAborted          | [:]        | ["aborted"]
        "empty"     | [:]                       | IncompleteException     | "Internal server error" | ErrorType.DataFetchingException     | [code: 7]  | ["empty"]
        "untyped"   | [:]                       | IncompleteException     | "No type"               | ErrorType.DataFetchingException     | [code: 7]  | ["untyped"]
        "empty"     | ["spec.incomplete": true] | IncompleteException     | "Internal server error" | ErrorType.DataFetchingException     | [code: 7]  | ["empty"]
        // a handler's error with a path and locations of its own
        "empty"     | ["spec.incomplete": true, "spec.coordinates": true] | IncompleteException     | "Internal server error" | ErrorType.DataFetchingException     | [code: 7]  | ["custom"]
        "untyped"   | ["spec.incomplete": true, "spec.coordinates": true] | IncompleteException     | "No type"               | ErrorType.DataFetchingException     | [code: 7]  | ["custom"]
        "typed"     | ["spec.incomplete": true, "spec.coordinates": true] | IncompleteException     | "Internal server error" | ErrorType.ValidationError           | [code: 7]  | ["custom"]
    }

    void "the distance of a type to its supertypes counts superclasses and interfaces"() {
        expect:
        GraphQLErrorMapper.distance(BookNotFoundException, BookNotFoundException) == 0
        GraphQLErrorMapper.distance(BookNotFoundException, BookException) == 1
        GraphQLErrorMapper.distance(BookNotFoundException, RuntimeException) == 2
        GraphQLErrorMapper.distance(BookNotFoundException, Serializable) == 5
        GraphQLErrorMapper.distance(String, Number) == Integer.MAX_VALUE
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
                type Query { failing: String, notFound: String, skipped: String, bookError: String, unsupported: String, checked: String, waited: String, argument(id: ID): String, ok: String, aborted: String, empty: String, untyped: String, typed: String }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("failing", { throw new IllegalStateException("secret detail") } as DataFetcher)
                            .dataFetcher("notFound", { throw new BookNotFoundException("1") } as DataFetcher)
                            .dataFetcher("argument", { env -> throw new BookNotFoundException(env.getArgument("id")) } as DataFetcher)
                            .dataFetcher("skipped", { throw new BookNotFoundException("skip") } as DataFetcher)
                            .dataFetcher("bookError", { throw new BookException("broken") } as DataFetcher)
                            .dataFetcher("unsupported", { throw new UnsupportedOperationException() } as DataFetcher)
                            .dataFetcher("ok", { "ok" } as DataFetcher)
                            .dataFetcher("aborted", { throw new AbortExecutionException() } as DataFetcher)
                            .dataFetcher("empty", { throw new IncompleteException(null) } as DataFetcher)
                            .dataFetcher("typed", { throw new IncompleteException(null, ErrorType.ValidationError) } as DataFetcher)
                            .dataFetcher("untyped", { throw new IncompleteException("No type") } as DataFetcher)
                            .dataFetcher("checked", { throw new IOException("checked") } as DataFetcher)
                            .dataFetcher("waited", { CompletableFuture.failedFuture(new BookNotFoundException("2")).get() } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    static class BookException extends RuntimeException {
        BookException(String message) {
            super(message)
        }
    }

    static class BookNotFoundException extends BookException {
        BookNotFoundException(String id) {
            super(id)
        }
    }

    /**
     * An error that may lack a message or a type, though every error should have both.
     */
    static class IncompleteException extends RuntimeException implements graphql.GraphQLError {
        List<Object> path
        List<graphql.language.SourceLocation> locations

        final graphql.ErrorClassification errorType

        IncompleteException(String message, graphql.ErrorClassification errorType = null) {
            super(message)
            this.errorType = errorType
        }

        @Override
        Map<String, Object> getExtensions() {
            return [code: 7]
        }
    }

    @Singleton
    @Requires(property = "spec.incomplete")
    static class IncompleteHandler implements GraphQLExceptionHandler<IncompleteException> {
        @Value('${spec.coordinates:false}')
        boolean coordinates

        @Override
        graphql.GraphQLError handle(IncompleteException exception, graphql.GraphQLError error) {
            if (coordinates) {
                exception.path = ["custom"]
                exception.locations = [new graphql.language.SourceLocation(7, 9)]
            }
            return exception
        }
    }

    @Singleton
    @Requires(property = "spec.handlers")
    static class BookNotFoundHandler implements GraphQLExceptionHandler<BookNotFoundException> {
        @Override
        graphql.GraphQLError handle(BookNotFoundException exception, graphql.GraphQLError error) {
            if (exception.message == "skip") {
                return null
            }
            return graphql.GraphQLError.newError().message("No such book: " + exception.message).build()
        }
    }

    @Singleton
    @Requires(property = "spec.handlers")
    static class BookHandler implements GraphQLExceptionHandler<BookException> {
        @Override
        graphql.GraphQLError handle(BookException exception, graphql.GraphQLError error) {
            return graphql.GraphQLError.newError().message("Book error: " + exception.message).build()
        }
    }

    @Singleton
    @Requires(property = "spec.handlers")
    static class RuntimeHandler implements GraphQLExceptionHandler<RuntimeException> {
        @Override
        graphql.GraphQLError handle(RuntimeException exception, graphql.GraphQLError error) {
            return graphql.GraphQLError.newError().message("Runtime: " + exception.message).build()
        }
    }

    @Singleton
    @Requires(property = "spec.handlers")
    static class SecondUnsupportedHandler implements GraphQLExceptionHandler<UnsupportedOperationException> {
        @Override
        graphql.GraphQLError handle(UnsupportedOperationException exception, graphql.GraphQLError error) {
            return graphql.GraphQLError.newError().message("Unsupported, second").build()
        }

        @Override
        int getOrder() {
            return 2
        }
    }

    @Singleton
    @Requires(property = "spec.handlers")
    static class FirstUnsupportedHandler implements GraphQLExceptionHandler<UnsupportedOperationException> {
        @Override
        graphql.GraphQLError handle(UnsupportedOperationException exception, graphql.GraphQLError error) {
            return graphql.GraphQLError.newError().message("Unsupported, first").build()
        }

        @Override
        int getOrder() {
            return 1
        }
    }

    @Singleton
    @Requires(property = "spec.handlers")
    static class Resolver implements GraphQLExceptionResolver {
        @Override
        graphql.GraphQLError resolve(Throwable exception, graphql.GraphQLError error) {
            return graphql.GraphQLError.newError().message("Resolved: " + exception.message).path(error.path).build()
        }
    }

    @Singleton
    @Requires(property = "spec.methods")
    static class BookErrors {

        @GraphQLError
        graphql.GraphQLError notFound(BookNotFoundException exception, DataFetchingEnvironment environment) {
            if (exception.message == "skip") {
                return null
            }
            String id = environment.getArgument("id") ?: exception.message
            return graphql.GraphQLError.newError().message("No book ${id} for ${environment.field.name}").build()
        }

        @GraphQLError
        List<graphql.GraphQLError> bookError(BookException exception, graphql.GraphQLError error) {
            return [graphql.GraphQLError.newError().message("Book error: " + exception.message).build(),
                    graphql.GraphQLError.newError().message("at " + error.path).build()]
        }
    }

    @Singleton
    @Requires(property = "spec.fallback")
    static class FallbackHandler implements GraphQLExceptionHandler<RuntimeException> {
        @Override
        graphql.GraphQLError handle(RuntimeException exception, graphql.GraphQLError error) {
            return graphql.GraphQLError.newError().message("Fallback").build()
        }
    }

    @Singleton
    @Requires(property = "spec.located")
    static class LocatedErrors {

        @GraphQLError
        graphql.GraphQLError notFound(BookNotFoundException exception) {
            return graphql.GraphQLError.newError().message("located only")
                    .location(new graphql.language.SourceLocation(7, 9)).build()
        }

        @GraphQLError
        graphql.GraphQLError bookError(BookException exception) {
            return graphql.GraphQLError.newError().message("with path only").path(["custom"]).build()
        }
    }

    @Singleton
    @Requires(property = "spec.strings")
    static class InvalidListErrors {

        @GraphQLError
        List<String> strings(BookException exception) {
            return ["not an error"]
        }
    }

    @Singleton
    @Requires(property = "spec.raw")
    static class RawListErrors {

        @GraphQLError
        List raw(BookException exception) {
            if (exception instanceof BookNotFoundException) {
                return ["not an error"]
            }
            return [graphql.GraphQLError.newError().message("Raw: " + exception.message).build()]
        }
    }

    @Singleton
    @Requires(property = "spec.invalid")
    static class InvalidErrors {

        @GraphQLError
        graphql.GraphQLError invalid(String notAnException) {
            return null
        }
    }
}
