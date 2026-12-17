package io.micronaut.graphql

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.ParseAndValidate
import graphql.ParseAndValidateResult
import graphql.execution.ExecutionId
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.execution.preparsed.PreparsedDocumentEntry
import graphql.introspection.GoodFaithIntrospection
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
import spock.util.concurrent.PollingConditions

import java.lang.ref.WeakReference
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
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

    void "a GraphQL derived from the bean for another schema does not reuse the documents validated against the bean's schema"() {
        given:
        context = ApplicationContext.run(["spec.name": DocumentCacheSchemaSpec.simpleName, "spec.restriction": "schema"])
        GraphQL graphQL = context.getBean(GraphQL)
        CachingPreparsedDocumentProvider cache = graphQL.preparsedDocumentProvider as CachingPreparsedDocumentProvider
        GraphQL derived = graphQL.transform { it.schema(restrictedSchema()) }

        when: "the bean executes a document"
        ExecutionResult full = graphQL.execute(ExecutionInput.newExecutionInput("{ secret open }").build())

        then: "it is cached"
        full.data == [secret: "s3cr3t", open: "hello"]
        cache.size() == 1

        when: "the derived GraphQL, which shares the cache, executes the same document"
        ExecutionResult restricted = derived.execute(ExecutionInput.newExecutionInput("{ secret open }").build())

        then: "it is validated against the derived GraphQL's own schema"
        restricted.errors*.message.any { it.contains("secret") }
        !restricted.isDataPresent()

        when: "both execute it again"
        ExecutionResult fullAgain = graphQL.execute(ExecutionInput.newExecutionInput("{ secret open }").build())
        ExecutionResult restrictedAgain = derived.execute(ExecutionInput.newExecutionInput("{ secret open }").build())

        then:
        fullAgain.data == [secret: "s3cr3t", open: "hello"]
        restrictedAgain.errors*.message.any { it.contains("secret") }
        !restrictedAgain.isDataPresent()
    }

    void "a GraphQL that keeps the cache but not the instrumentation that records the schema caches nothing"() {
        given:
        context = ApplicationContext.run(["spec.name": DocumentCacheSchemaSpec.simpleName, "spec.restriction": "schema"])
        GraphQL graphQL = context.getBean(GraphQL)
        CachingPreparsedDocumentProvider cache = graphQL.preparsedDocumentProvider as CachingPreparsedDocumentProvider
        GraphQL derived = graphQL.transform { it.schema(restrictedSchema()).instrumentation(SimplePerformantInstrumentation.INSTANCE) }

        when:
        ExecutionResult result = derived.execute(ExecutionInput.newExecutionInput("{ open }").build())

        then: "the document is validated, and not cached for any schema"
        result.data == [open: "hello"]
        cache.size() == 0

        when: "the derived GraphQL sends a document the bean's schema accepts"
        ExecutionResult restricted = derived.execute(ExecutionInput.newExecutionInput("{ secret open }").build())

        then: "it is validated against the derived schema"
        restricted.errors*.message.any { it.contains("secret") }
        cache.size() == 0
    }

    void "a context used again by a GraphQL that does not record the schema has no schema of an earlier execution: #input"() {
        given:
        context = ApplicationContext.run(["spec.name": DocumentCacheSchemaSpec.simpleName, "spec.restriction": "schema"])
        GraphQL graphQL = context.getBean(GraphQL)
        GraphQL derived = graphQL.transform { it.schema(restrictedSchema()).instrumentation(SimplePerformantInstrumentation.INSTANCE) }
        ExecutionInput executionInput = input == "with its execution id"
                ? ExecutionInput.newExecutionInput("{ secret open }").executionId(ExecutionId.from("reused")).build()
                : ExecutionInput.newExecutionInput("{ secret open }").build()

        when: "the bean executes the document, which is cached for its schema"
        ExecutionResult full = graphQL.execute(executionInput)

        then:
        full.data == [secret: "s3cr3t", open: "hello"]

        when: "a GraphQL with another schema, which keeps the cache but not the instrumentation, executes the same input"
        ExecutionResult restricted = derived.execute(executionInput)

        then: "the document is validated against its schema, rather than taken from the cache for the bean's"
        restricted.errors*.message.any { it.contains("secret") }
        !restricted.isDataPresent()

        where:
        input << ["again", "with its execution id"]
    }

    void "executions that share a context and overlap do not take each other's schema"() {
        given:
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(100, 100_000, 65_536, false)
        GraphQLSchema full = new SchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse("type Query { secret: String, open: String }"), RuntimeWiring.newRuntimeWiring().build())
        GraphQLSchema restricted = restrictedSchema()
        ExecutionInput input = ExecutionInput.newExecutionInput("{ secret open }").executionId(ExecutionId.from("shared")).build()

        when: "an execution against each schema records it before either takes it"
        cache.schemas().instrumentSchema(full, new InstrumentationExecutionParameters(input, full), null)
        cache.schemas().instrumentSchema(restricted, new InstrumentationExecutionParameters(input, restricted), null)
        PreparsedDocumentEntry fullEntry = cache.getDocumentAsync(input, { validate(full, it) }).get()
        PreparsedDocumentEntry restrictedEntry = cache.getDocumentAsync(input, { validate(restricted, it) }).get()

        then: "each validates the document against its own schema, and neither caches it"
        !fullEntry.hasErrors()
        restrictedEntry.hasErrors()
        cache.size() == 0

        when: "a later execution against the restricted schema sends the document"
        ExecutionInput later = ExecutionInput.newExecutionInput("{ secret open }").build()
        cache.schemas().instrumentSchema(restricted, new InstrumentationExecutionParameters(later, restricted), null)
        PreparsedDocumentEntry laterEntry = cache.getDocumentAsync(later, { validate(restricted, it) }).get()

        then: "it is validated against that schema"
        laterEntry.hasErrors()
    }

    void "an execution with the execution id of another that shares its context does not take its schema"() {
        given: "a document cached for the full schema"
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(100, 100_000, 65_536, false)
        GraphQLSchema full = new SchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse("type Query { secret: String, open: String }"), RuntimeWiring.newRuntimeWiring().build())
        GraphQLSchema restricted = restrictedSchema()
        ExecutionInput first = ExecutionInput.newExecutionInput("{ secret open }").build()
        cache.schemas().instrumentSchema(full, new InstrumentationExecutionParameters(first, full), null)
        cache.getDocumentAsync(first, { validate(full, it) }).get()

        and: "two inputs with one execution id and one context"
        ExecutionInput recording = ExecutionInput.newExecutionInput("{ secret open }").executionId(ExecutionId.from("shared")).build()
        ExecutionInput other = recording.transform { it.executionId(ExecutionId.from("shared")) }

        when: "one records the full schema, and the other, against the restricted schema, which records none, asks first"
        cache.schemas().instrumentSchema(full, new InstrumentationExecutionParameters(recording, full), null)
        PreparsedDocumentEntry entry = cache.getDocumentAsync(other, { validate(restricted, it) }).get()

        then: "the other validates the document against its own schema"
        other.graphQLContext.is(recording.graphQLContext)
        cache.size() == 1
        entry.hasErrors()
    }

    void "an input used again by an execution that records no schema does not take the schema of its earlier execution"() {
        given:
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(100, 100_000, 65_536, false)
        GraphQLSchema full = new SchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse("type Query { secret: String, open: String }"), RuntimeWiring.newRuntimeWiring().build())
        GraphQLSchema restricted = restrictedSchema()
        ExecutionInput input = ExecutionInput.newExecutionInput("{ secret open }").executionId(ExecutionId.from("reused")).build()

        when: "the input records the full schema on one thread, and asks for its document on another"
        cache.schemas().instrumentSchema(full, new InstrumentationExecutionParameters(input, full), null)
        PreparsedDocumentEntry elsewhere = CompletableFuture.supplyAsync({ cache.getDocumentAsync(input, { validate(restricted, it) }).get() }).get()

        then: "the other thread has no schema recorded for it"
        elsewhere.hasErrors()
        cache.size() == 0

        when: "the full schema's execution takes it, and the input is then executed again without a recording"
        cache.getDocumentAsync(input, { validate(full, it) }).get()
        PreparsedDocumentEntry again = cache.getDocumentAsync(input, { validate(restricted, it) }).get()

        then: "the document is cached for the full schema only, and validated against the restricted one"
        cache.size() == 1
        again.hasErrors()
    }

    void "a schema that no execution took does not keep the next execution on the thread from the cache"() {
        given:
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(100, 100_000, 65_536, false)
        GraphQLSchema schema = restrictedSchema()
        ExecutionInput untaken = ExecutionInput.newExecutionInput("{ open }").build()
        ExecutionInput next = ExecutionInput.newExecutionInput("{ open }").build()

        when: "an execution records its schema but asks another provider for its document, and the next one records its own"
        cache.schemas().instrumentSchema(schema, new InstrumentationExecutionParameters(untaken, schema), null)
        cache.schemas().instrumentSchema(schema, new InstrumentationExecutionParameters(next, schema), null)
        cache.getDocumentAsync(next, { validate(schema, it) }).get()

        then:
        cache.size() == 1
    }

    void "a GraphQL whose documents are not cached records the schema of a request for interceptors only"() {
        given: "a fetch that is pending, so that the result has not cleared the thread when the execution returns"
        CompletableFuture<Object> value = new CompletableFuture<>()
        GraphQL graphQL = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse("type Query { open: String }"), pendingWiring(value)))
                .instrumentation(CachingPreparsedDocumentProvider.SCHEMA_RECORDING)
                .build()
        ExecutionInput input = ExecutionInput.newExecutionInput("{ open }").build()

        when:
        CompletableFuture<ExecutionResult> execution = graphQL.executeAsync(input)
        def recorded = CachingPreparsedDocumentProvider.recordedOnThread()

        then: "nothing that a cache would read is left on the thread that started the execution"
        !execution.isDone()
        recorded == null

        when:
        ExecutionResult result = completeElsewhere(execution, value)

        then:
        result.errors.isEmpty()
        result.data == [open: "hello"]
    }

    void "an input executed again through the cache does not take the schema that its execution through another document provider recorded"() {
        given:
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(100, 100_000, 65_536, false)
        CompletableFuture<Object> value = new CompletableFuture<>()
        GraphQLSchema restricted = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { open: String }"), pendingWiring(value))
        GraphQLSchema full = new SchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse("type Query { secret: String, open: String }"), RuntimeWiring.newRuntimeWiring().build())
        GraphQL recording = GraphQL.newGraphQL(restricted).instrumentation(cache.schemas()).build()
        GraphQL caching = GraphQL.newGraphQL(full).preparsedDocumentProvider(cache).build()
        ExecutionInput input = ExecutionInput.newExecutionInput("{ open }").executionId(ExecutionId.from("reused")).build()

        when: "the input's execution records the restricted schema, asks another provider for its document, and completes on another thread"
        ExecutionResult first = completeElsewhere(recording.executeAsync(input), value)

        and: "it is executed again on this thread, through the cache, against the full schema, without a recording"
        ExecutionResult second = caching.execute(input)

        then: "its document is not cached for the restricted schema"
        first.errors.isEmpty()
        second.errors.isEmpty()
        cache.size() == 0
    }

    void "a recording that an execution completing on another thread leaves behind does not keep its input and schema"() {
        when: "an execution records its schema, asks another provider for its document, and completes on another thread"
        WeakReference<GraphQLSchema> schema = executeElsewhere(new CachingPreparsedDocumentProvider(100, 100_000, 65_536, false))

        then: "its recording is left on this thread, but holds neither its input nor its schema once the execution ends"
        CachingPreparsedDocumentProvider.recordedOnThread() instanceof CachingPreparsedDocumentProvider.RecordedSchema
        new PollingConditions(timeout: 10, delay: 0.05).eventually {
            System.gc()
            assert schema.get() == null
            assert ((CachingPreparsedDocumentProvider.RecordedSchema) CachingPreparsedDocumentProvider.recordedOnThread()).input() == null
        }
    }

    private static WeakReference<GraphQLSchema> executeElsewhere(CachingPreparsedDocumentProvider cache) {
        CompletableFuture<Object> value = new CompletableFuture<>()
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { open: String }"), pendingWiring(value))
        GraphQL graphQL = GraphQL.newGraphQL(schema).instrumentation(cache.schemas()).build()
        ExecutionResult result = completeElsewhere(graphQL.executeAsync(ExecutionInput.newExecutionInput("{ open }").build()), value)
        assert result.errors.isEmpty()
        return new WeakReference<>(schema)
    }

    private static RuntimeWiring pendingWiring(CompletableFuture<Object> value) {
        RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("open", { value } as DataFetcher))
                .build()
    }

    /**
     * Completes the value of a fetcher on another thread once the execution has started, so that
     * its result completes there, and waits for it.
     */
    private static ExecutionResult completeElsewhere(CompletableFuture<ExecutionResult> execution, CompletableFuture<Object> value) {
        ExecutorService other = Executors.newSingleThreadExecutor()
        try {
            other.submit({ value.complete("hello") } as Runnable).get(10, TimeUnit.SECONDS)
            return execution.get(10, TimeUnit.SECONDS)
        } finally {
            other.shutdownNow()
        }
    }

    void "an execution whose document another provider gives leaves no recording on the thread"() {
        given:
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(100, 100_000, 65_536, false)
        GraphQL graphQL = GraphQL.newGraphQL(restrictedSchema()).instrumentation(cache.schemas()).build()

        when:
        ExecutionResult result = graphQL.execute(ExecutionInput.newExecutionInput("{ open }").build())

        then:
        result.errors.isEmpty()
        CachingPreparsedDocumentProvider.recordedOnThread() == null
    }

    void "a document validated without good-faith introspection is not served to a request that has it"() {
        given:
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(100, 100_000, 65_536, false)
        GraphQL graphQL = GraphQL.newGraphQL(restrictedSchema())
                .preparsedDocumentProvider(cache)
                .instrumentation(cache.schemas())
                .build()
        String document = "{ __schema { types { fields { type { fields { type { fields { name } } } } } } } }"

        when: "a request that opts out of good-faith introspection executes the document"
        ExecutionResult lax = graphQL.execute(ExecutionInput.newExecutionInput(document)
                .graphQLContext([(GoodFaithIntrospection.GOOD_FAITH_INTROSPECTION_DISABLED): true]))

        and: "a request that does not executes it"
        ExecutionResult strict = graphQL.execute(ExecutionInput.newExecutionInput(document))

        then: "only the second is refused"
        lax.errors.isEmpty()
        !strict.errors.isEmpty()
        cache.size() == 1
    }

    private static PreparsedDocumentEntry validate(GraphQLSchema schema, ExecutionInput input) {
        ParseAndValidateResult result = ParseAndValidate.parseAndValidate(schema, input)
        return result.failure ? new PreparsedDocumentEntry(result.errors) : new PreparsedDocumentEntry(result.document)
    }

    private static GraphQLSchema restrictedSchema() {
        def wiring = RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("open", { "hello" } as DataFetcher))
                .build()
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { open: String }"), wiring)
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
