package io.micronaut.graphql

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.ParseAndValidate
import graphql.execution.preparsed.PreparsedDocumentEntry
import graphql.language.OperationDefinition
import graphql.parser.Parser
import graphql.parser.ParserOptions
import graphql.schema.DataFetcher
import graphql.schema.GraphQLSchema
import graphql.validation.QueryComplexityLimits
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.graphql.persisted.PersistedDocumentInterceptorSpec.FailingContextElement
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Hooks
import reactor.core.publisher.Mono
import reactor.core.scheduler.Schedulers
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Function
import java.util.function.Supplier

class DefaultGraphQLExecutorSpec extends Specification {

    static final AtomicInteger FETCHES = new AtomicInteger()
    static final AtomicInteger MUTATIONS = new AtomicInteger()
    static final AtomicInteger INSTANCES = new AtomicInteger()
    static final AtomicInteger CUSTOMIZED = new AtomicInteger()
    static final AtomicReference<ExecutionInput> LAST_INPUT = new AtomicReference<>()
    // the request a customizer is given: one executed without it skips the customizer
    static final HttpRequest<?> HTTP_REQUEST = HttpRequest.POST("/graphql", "")
    static volatile CountDownLatch PENDING_STARTED = new CountDownLatch(1)
    static volatile CountDownLatch BLOCKING_STARTED = new CountDownLatch(1)
    static volatile CountDownLatch BLOCKING_RELEASE = new CountDownLatch(1)
    static volatile CountDownLatch ASYNC_EMIT = new CountDownLatch(1)
    static volatile CountDownLatch PROCEED = new CountDownLatch(1)
    static volatile CountDownLatch PROCEEDED = new CountDownLatch(1)
    static volatile CountDownLatch INTERCEPTOR_RELEASE = new CountDownLatch(1)
    static volatile CountDownLatch SLEEPING = new CountDownLatch(1)
    static volatile CountDownLatch INTERRUPTED = new CountDownLatch(1)
    static final AtomicInteger SECOND_FETCHES = new AtomicInteger()
    static final AtomicReference<CompletionStage<ExecutionResult>> PROCEEDED_STAGE = new AtomicReference<>()

    @AutoCleanup
    ApplicationContext context

    def setup() {
        FETCHES.set(0)
        MUTATIONS.set(0)
        INSTANCES.set(0)
        CUSTOMIZED.set(0)
        LAST_INPUT.set(null)
        PENDING_STARTED = new CountDownLatch(1)
        BLOCKING_STARTED = new CountDownLatch(1)
        BLOCKING_RELEASE = new CountDownLatch(1)
        ASYNC_EMIT = new CountDownLatch(1)
        PROCEED = new CountDownLatch(1)
        PROCEEDED = new CountDownLatch(1)
        INTERCEPTOR_RELEASE = new CountDownLatch(1)
        SLEEPING = new CountDownLatch(1)
        INTERRUPTED = new CountDownLatch(1)
        SECOND_FETCHES.set(0)
        PROCEEDED_STAGE.set(null)
    }

    void "a subclass of the default customizer is invoked"() {
        given:
        start("subclass")

        when:
        ExecutionResult result = execute(GraphQLRequest.builder("{ hello }").httpRequest(HTTP_REQUEST).build())

        then:
        result.data == [hello: "world"]
        CUSTOMIZED.get() == 1
    }

    void "a request executed without an HTTP request skips the customizer, which is given one"() {
        given:
        start("subclass")

        when:
        ExecutionResult result = execute(GraphQLRequest.builder("{ hello }").build())

        then:
        result.data == [hello: "world"]
        CUSTOMIZED.get() == 0
    }

    void "a customizer that completes empty stops the request before execution"() {
        given:
        start("empty")

        when:
        ExecutionResult result = execute(GraphQLRequest.builder("{ hello }").httpRequest(HTTP_REQUEST).build())

        then:
        !result.dataPresent
        result.errors[0].message == "The request was not executed"
        FETCHES.get() == 0
    }

    void "cancelling the result with a customizer installed cancels the execution in progress"() {
        given:
        start("passthrough")

        when:
        CompletableFuture<ExecutionResult> result = executor().execute(GraphQLRequest.builder("{ pending }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()
        assert PENDING_STARTED.await(30, TimeUnit.SECONDS)
        result.cancel(false)

        then:
        LAST_INPUT.get().cancelled
    }

    void "cancelling the result cancels the execution when an interceptor returns a stage that depends on Chain.proceed"() {
        given:
        start("passthrough", ["spec.interceptor": "dependent"])

        when:
        CompletableFuture<ExecutionResult> result = executor().execute(GraphQLRequest.builder("{ pending }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()
        boolean started = PENDING_STARTED.await(5, TimeUnit.SECONDS)
        result.cancel(false)

        then:
        started
        LAST_INPUT.get().cancelled
    }

    void "an interceptor that proceeds after the result was cancelled does not start the execution"() {
        given:
        start("passthrough", ["spec.interceptor": "deferred"])

        when: "the result is cancelled before the interceptor proceeds"
        CompletableFuture<ExecutionResult> result = executor().execute(GraphQLRequest.builder("{ pending }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()
        result.cancel(false)
        PROCEED.countDown()
        boolean proceeded = PROCEEDED.await(5, TimeUnit.SECONDS)

        then: "the stage that Chain.proceed returned is cancelled, and the operation did not start"
        proceeded
        PROCEEDED_STAGE.get().toCompletableFuture().isCompletedExceptionally()
        LAST_INPUT.get() == null
        PENDING_STARTED.count == 1
    }

    void "cancelling the result while an asynchronous customizer's input runs a synchronous fetcher cancels the input"() {
        given:
        start("async")

        when:
        CompletableFuture<ExecutionResult> result = executor().execute(GraphQLRequest.builder("{ blocking }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()
        // the customizer emits only now, once the executor waits on it, so the fetcher runs on the
        // worker, whose thread can take a while to start in a busy build
        ASYNC_EMIT.countDown()
        boolean started = BLOCKING_STARTED.await(30, TimeUnit.SECONDS)
        result.cancel(false)

        then: "the input is cancelled while the fetcher is still running"
        started
        LAST_INPUT.get().cancelled
        BLOCKING_RELEASE.count == 1

        cleanup:
        BLOCKING_RELEASE.countDown()
    }

    void "the timeout counts from the start of the request, and covers #description"() {
        given:
        start(customizer, ["graphql.execution.timeout": "300ms"] + properties)

        when:
        CompletionStage<ExecutionResult> stage = executor().execute(GraphQLRequest.builder("{ hello }").httpRequest(HTTP_REQUEST).build())
        ExecutionResult result = stage.toCompletableFuture().get(3, TimeUnit.SECONDS)

        then: "the request times out, and is not executed"
        result.errors*.errorType == [GraphQLErrorType.TIMEOUT]
        FETCHES.get() == 0

        cleanup:
        INTERCEPTOR_RELEASE.countDown()

        where:
        description                       | customizer | properties
        "an interceptor that blocks"      | "none"     | ["spec.interceptor": "blocking"]
        "a customizer that never emits"   | "never"    | [:]
    }

    void "the timeout cancels an execution whose synchronous data fetcher still runs on the request's thread"() {
        given:
        start("passthrough", ["graphql.execution.timeout": "300ms"])

        when:
        ExecutionResult result = execute(GraphQLRequest.builder("{ blocking }").httpRequest(HTTP_REQUEST).build())

        then: "the input is cancelled while the fetcher is still running"
        result.errors*.errorType == [GraphQLErrorType.TIMEOUT]
        LAST_INPUT.get().cancelled
        BLOCKING_RELEASE.count == 1

        cleanup:
        BLOCKING_RELEASE.countDown()
    }

    void "a data fetcher that blocks is interrupted when the request #description, and the next data fetcher does not start"() {
        given:
        start("none", ["graphql.execution.timeout": timeout])

        when:
        CompletableFuture<ExecutionResult> result = executor().execute(GraphQLRequest.builder("{ sleeping second }").build()).toCompletableFuture()
        SLEEPING.await(5, TimeUnit.SECONDS)
        if (cancel) {
            result.cancel(false)
        }

        then: "the blocked data fetcher is interrupted"
        INTERRUPTED.await(5, TimeUnit.SECONDS)
        cancel ? result.cancelled : result.get(5, TimeUnit.SECONDS).errors*.errorType == [GraphQLErrorType.TIMEOUT]

        when: "the execution had the time to go on"
        Thread.sleep(300)

        then: "the next data fetcher did not start"
        SECOND_FETCHES.get() == 0

        where:
        description     | timeout | cancel
        "times out"     | "300ms" | false
        "is cancelled"  | "30s"   | true
    }

    void "a GraphQL bean that is not a singleton is resolved for each execution"() {
        given:
        start("none")

        when:
        execute(GraphQLRequest.builder("{ hello }").build())
        execute(GraphQLRequest.builder("{ hello }").build())

        then:
        INSTANCES.get() == 2
    }

    void "an interceptor that passes on a new request keeps the restriction of the one it received"() {
        given:
        start("none")

        when: "a query-only request is replaced by one built from scratch, which allows anything"
        ExecutionResult result = execute(GraphQLRequest.builder("{ hello }")
                .extensions([replace: "mutation { bump }"])
                .allowedOperations(EnumSet.of(OperationDefinition.Operation.QUERY))
                .build())

        then:
        result.errors[0].message.contains("cannot execute a mutation")
        MUTATIONS.get() == 0
    }

    void "the document cache keys on the parser options and limits of the request, and skips requests with their own rules"() {
        given:
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(10, 1_000_000, 65_536, false)
        AtomicInteger parses = new AtomicInteger()
        Function<ExecutionInput, PreparsedDocumentEntry> parse = { ExecutionInput input ->
            parses.incrementAndGet()
            new PreparsedDocumentEntry(Parser.parse(input.query))
        }
        ParserOptions lax = ParserOptions.newParserOptions().maxTokens(1000).build()
        ParserOptions strict = ParserOptions.newParserOptions().maxTokens(10).build()
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { hello: String }"), RuntimeWiring.MOCKED_WIRING)
        def input = { Map<Object, Object> context ->
            // with the schema that the instrumentation records for the request
            recorded(ExecutionInput.newExecutionInput().query("{ hello }").graphQLContext(context).build(), schema)
        }

        when:
        cache.getDocumentAsync(input([(ParserOptions): lax]), parse).join()
        cache.getDocumentAsync(input([(ParserOptions): lax]), parse).join()

        then: "the same settings share an entry"
        parses.get() == 1

        when:
        cache.getDocumentAsync(input([(ParserOptions): strict]), parse).join()

        then: "stricter settings parse and validate again"
        parses.get() == 2

        when: "only the limits differ"
        QueryComplexityLimits limits = QueryComplexityLimits.newLimits().maxDepth(5).build()
        cache.getDocumentAsync(input([(ParserOptions): lax, (QueryComplexityLimits.KEY): limits]), parse).join()

        then: "the document is validated again"
        parses.get() == 3

        when:
        cache.getDocumentAsync(input([(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT): { true }]), parse).join()
        cache.getDocumentAsync(input([(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT): { true }]), parse).join()

        then: "a request that picks its own rules is never cached"
        parses.get() == 5
        cache.size() == 3
    }

    void "oversized documents are not cached and structurally equal settings share cache entries"() {
        given:
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(10, 1_000_000, 20, false)
        AtomicInteger parses = new AtomicInteger()
        Function<ExecutionInput, PreparsedDocumentEntry> parse = { ExecutionInput input ->
            parses.incrementAndGet()
            new PreparsedDocumentEntry(Parser.parse(input.query))
        }
        ParserOptions p1 = ParserOptions.newParserOptions().maxTokens(1000).build()
        ParserOptions p2 = ParserOptions.newParserOptions().maxTokens(1000).build()
        QueryComplexityLimits l1 = QueryComplexityLimits.newLimits().maxDepth(5).build()
        QueryComplexityLimits l2 = QueryComplexityLimits.newLimits().maxDepth(5).build()
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { hello: String }"), RuntimeWiring.MOCKED_WIRING)

        when:
        cache.getDocumentAsync(recorded(ExecutionInput.newExecutionInput().query("{ hello }")
                .graphQLContext([(ParserOptions): p1, (QueryComplexityLimits.KEY): l1]).build(), schema), parse).join()
        cache.getDocumentAsync(recorded(ExecutionInput.newExecutionInput().query("{ hello }")
                .graphQLContext([(ParserOptions): p2, (QueryComplexityLimits.KEY): l2]).build(), schema), parse).join()

        then:
        parses.get() == 1
        cache.size() == 1

        when:
        cache.getDocumentAsync(recorded(ExecutionInput.newExecutionInput().query("{ hello hello hello hello }")
                .build(), schema), parse).join()

        then:
        parses.get() == 2
        cache.size() == 1
    }

    void "default limits allow standard IntrospectionQuery"() {
        given:
        start("none")

        when:
        ExecutionResult result = execute(GraphQLRequest.builder(graphql.introspection.IntrospectionQuery.INTROSPECTION_QUERY).build())

        then:
        result.errors.isEmpty()
        result.data != null
    }

    void "execution and http configurations validate positive limits and timeouts"() {
        given:
        GraphQLExecutionConfiguration exec = new GraphQLExecutionConfiguration()
        GraphQLHttpConfiguration http = new GraphQLHttpConfiguration()

        when:
        exec.setTimeout(java.time.Duration.ZERO)
        then:
        thrown(IllegalArgumentException)

        when:
        exec.documentCache.setMaximumDocumentLength(0)
        then:
        thrown(IllegalArgumentException)

        when:
        exec.documentCache.setMaximumWeight(0)
        then:
        thrown(IllegalArgumentException)

        when:
        http.batching.setMaxSize(0)
        then:
        thrown(IllegalArgumentException)
    }

    void "a limit set to zero or less is disabled"() {
        given:
        GraphQLExecutionConfiguration.LimitsConfiguration limits = new GraphQLExecutionConfiguration().limits

        when:
        limits.maxDepth = value
        limits.maxComplexity = value
        limits.maxTokens = value
        limits.maxDocumentLength = value
        limits.maxErrors = value

        then:
        limits.maxDepth == null
        limits.maxComplexity == null
        limits.maxTokens == null
        limits.maxDocumentLength == null
        limits.maxErrors == null

        where:
        value << [0, -1, null]
    }

    void "an observer that fails to start does not fail the request, and the observations of the others are completed"() {
        given:
        start("none", ["spec.observers": true])
        def observers = context.getBeansOfType(RecordingObserver).sort { it.order }

        when:
        ExecutionResult result = execute(GraphQLRequest.builder("{ hello }").build())

        then:
        result.data == [hello: "world"]
        observers*.outcomes == [[GraphQLRequestOutcome.SUCCESS], [GraphQLRequestOutcome.SUCCESS]]
    }

    void "the observations of a request end when #what throws an Error"() {
        given:
        start(customizer, ["spec.observers": true, "spec.interceptor": interceptor])
        def observers = context.getBeansOfType(RecordingObserver).sort { it.order }

        when:
        CompletableFuture<ExecutionResult> result = executor()
                .execute(GraphQLRequest.builder("{ hello }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()
        result.get(5, TimeUnit.SECONDS)

        then: "the request fails with it"
        ExecutionException e = thrown()
        e.cause instanceof NoClassDefFoundError
        observers*.outcomes == [[GraphQLRequestOutcome.INTERNAL_ERROR], [GraphQLRequestOutcome.INTERNAL_ERROR]]

        where:
        what             | customizer | interceptor
        "an interceptor" | "none"     | "error"
        "the customizer" | "error"    | "none"
    }

    void "an observer that throws an Error #when does not fail the request, and the observations of the others are completed"() {
        given:
        start("none", ["spec.observers": true, "spec.observer-error": when])
        def observers = context.getBeansOfType(RecordingObserver).sort { it.order }

        when:
        ExecutionResult result = execute(GraphQLRequest.builder("{ hello }").build())

        then:
        result.data == [hello: "world"]
        observers*.outcomes == [[GraphQLRequestOutcome.SUCCESS], [GraphQLRequestOutcome.SUCCESS]]

        where:
        when << ["as it starts", "as it completes"]
    }

    void "a request fails when its context cannot be restored on the thread that gives #what"() {
        given: "no hooks of Micronaut Reactor, which would restore the context first"
        start(customizer, ["reactor.enable-automatic-context-propagation": false, "reactor.enable-schedule-hook-context-propagation": false])
        Hooks.disableAutomaticContextPropagation()
        def element = new FailingContextElement(Thread.currentThread())
        GraphQLRequest request = GraphQLRequest.builder(document).httpRequest(HTTP_REQUEST).build()

        when:
        CompletableFuture<ExecutionResult> result = PropagatedContext.empty().plus(element).propagate({
            executor().execute(request).toCompletableFuture()
        } as Supplier<CompletableFuture<ExecutionResult>>)
        ASYNC_EMIT.countDown()
        result.get(5, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause.message == "no context"

        cleanup:
        Hooks.enableAutomaticContextPropagation()

        where:
        what                      | customizer | document
        "the customized input"    | "thread"   | "{ hello }"
        "the value it waited for" | "none"     | "{ later }"
    }

    void "the observations of a request end once each when its context cannot be restored on the thread that ends it"() {
        given:
        start("none", ["spec.observers": true])
        def observers = context.getBeansOfType(RecordingObserver).sort { it.order }

        when: "another thread cancels it"
        CompletableFuture<ExecutionResult> result = executeInFailingContext("{ pending }")
        assert PENDING_STARTED.await(5, TimeUnit.SECONDS)
        Thread.start { result.cancel(false) }.join(5000)

        then:
        result.cancelled
        observers*.outcomes == [[GraphQLRequestOutcome.CANCELLED], [GraphQLRequestOutcome.CANCELLED]]
    }

    void "cancelling a request cancels the execution behind an interceptor, though its context cannot be restored to do so"() {
        given:
        start("passthrough", ["spec.interceptor": "dependent"])

        when:
        CompletableFuture<ExecutionResult> result = executeInFailingContext("{ pending }")
        assert PENDING_STARTED.await(5, TimeUnit.SECONDS)
        Thread.start { result.cancel(false) }.join(5000)

        then:
        LAST_INPUT.get().cancelled
    }

    /**
     * Executes a request in a context that only this thread can restore.
     */
    private CompletableFuture<ExecutionResult> executeInFailingContext(String document) {
        return PropagatedContext.empty().plus(new FailingContextElement(Thread.currentThread())).propagate({
            executor().execute(GraphQLRequest.builder(document).httpRequest(HTTP_REQUEST).build()).toCompletableFuture()
        } as Supplier<CompletableFuture<ExecutionResult>>)
    }

    private void start(String customizer, Map<String, Object> properties = [:]) {
        context = ApplicationContext.run(["spec.name": DefaultGraphQLExecutorSpec.simpleName, "spec.customizer": customizer] + properties)
    }

    private GraphQLExecutor executor() {
        return context.getBean(GraphQLExecutor)
    }

    private ExecutionResult execute(GraphQLRequest request) {
        return executor().execute(request).toCompletableFuture().get(5, TimeUnit.SECONDS)
    }

    static abstract class RecordingObserver implements GraphQLRequestObserver {
        final List<GraphQLRequestOutcome> outcomes = new java.util.concurrent.CopyOnWriteArrayList<>()

        @Override
        GraphQLRequestObserver.Observation observe(GraphQLRequest request) {
            return { outcome, result, error -> outcomes.add(outcome) } as GraphQLRequestObserver.Observation
        }
    }

    @Singleton
    @Requires(property = "spec.observers")
    static class FirstObserver extends RecordingObserver {
        final int order = 1
    }

    @Singleton
    @Requires(property = "spec.observers")
    static class FailingObserver implements GraphQLRequestObserver {
        final int order = 2

        @Override
        GraphQLRequestObserver.Observation observe(GraphQLRequest request) {
            throw new IllegalStateException("cannot observe")
        }
    }

    @Singleton
    @Requires(property = "spec.observer-error")
    static class ErrorObserver implements GraphQLRequestObserver {
        final int order = 2
        @Property(name = "spec.observer-error")
        String when

        @Override
        GraphQLRequestObserver.Observation observe(GraphQLRequest request) {
            if (when == "as it starts") {
                throw new NoClassDefFoundError("example/Observer")
            }
            return { outcome, result, error -> throw new NoClassDefFoundError("example/Observer") } as GraphQLRequestObserver.Observation
        }
    }

    @Singleton
    @Requires(property = "spec.observers")
    static class LastObserver extends RecordingObserver {
        final int order = 3
    }

    @Factory
    @Requires(property = "spec.name", value = "DefaultGraphQLExecutorSpec")
    static class PrototypeFactory {

        @Bean
        @Prototype
        GraphQL graphQL() {
            INSTANCES.incrementAndGet()
            def registry = new SchemaParser().parse("""
                type Query { hello: String, pending: String, blocking: String, sleeping: String, second: String, later: String }
                type Mutation { bump: Int }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { FETCHES.incrementAndGet(); "world" } as DataFetcher)
                            .dataFetcher("later", { onceAllowed { "later" } } as DataFetcher)
                            .dataFetcher("pending", { PENDING_STARTED.countDown(); new CompletableFuture<String>() } as DataFetcher)
                            .dataFetcher("blocking", { BLOCKING_STARTED.countDown(); BLOCKING_RELEASE.await(30, TimeUnit.SECONDS); "done" } as DataFetcher)
                            .dataFetcher("sleeping", {
                                SLEEPING.countDown()
                                try {
                                    // e.g. a JDBC call that hangs
                                    Thread.sleep(10_000)
                                } catch (InterruptedException e) {
                                    INTERRUPTED.countDown()
                                    throw e
                                }
                                "awake"
                            } as DataFetcher)
                            .dataFetcher("second", { SECOND_FETCHES.incrementAndGet(); "second" } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                            .dataFetcher("bump", { MUTATIONS.incrementAndGet() } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "dependent")
    static class DependentInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            // a stage that depends on the one Chain.proceed returned: cancelling it does not cancel that one
            return chain.proceed(request).thenApply { it }
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "error")
    static class ErrorInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            throw new NoClassDefFoundError("example/Interceptor")
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "blocking")
    static class BlockingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            // blocks the thread that runs the chain, e.g. on a slow lookup
            INTERCEPTOR_RELEASE.await(5, TimeUnit.SECONDS)
            return chain.proceed(request)
        }
    }

    @Singleton
    @Requires(property = "spec.interceptor", value = "deferred")
    static class DeferredInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            // proceeds later, on a thread of its own, whether or not the stage it returned was cancelled
            CompletableFuture<ExecutionResult> result = new CompletableFuture<>()
            Thread.start {
                PROCEED.await(5, TimeUnit.SECONDS)
                CompletionStage<ExecutionResult> stage = chain.proceed(request)
                PROCEEDED_STAGE.set(stage)
                PROCEEDED.countDown()
                stage.whenComplete { r, e -> e == null ? result.complete(r) : result.completeExceptionally(e) }
            }
            return result
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "DefaultGraphQLExecutorSpec")
    static class ReplacingInterceptor implements GraphQLInterceptor {
        @Override
        CompletionStage<ExecutionResult> intercept(GraphQLRequest request, GraphQLInterceptor.Chain chain) {
            Object replace = request.extensions.get("replace")
            return chain.proceed(replace == null ? request : GraphQLRequest.builder(replace as String).build())
        }
    }

    @Singleton
    @Requires(property = "spec.customizer", value = "subclass")
    static class SubclassCustomizer extends DefaultGraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            CUSTOMIZED.incrementAndGet()
            return super.customize(executionInput, httpRequest, httpResponse)
        }
    }

    @Singleton
    @Requires(property = "spec.customizer", value = "empty")
    static class EmptyCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            return Publishers.empty()
        }
    }

    @Singleton
    @Requires(property = "spec.customizer", value = "error")
    static class ErrorCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            throw new NoClassDefFoundError("example/Customizer")
        }
    }

    @Singleton
    @Requires(property = "spec.customizer", value = "never")
    static class NeverCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            return Mono.never()
        }
    }

    @Singleton
    @Requires(property = "spec.customizer", value = "async")
    static class AsyncCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            LAST_INPUT.set(executionInput)
            // emits on another thread once the test allows it, and that thread then runs the synchronous fetcher
            return Mono.fromCallable {
                ASYNC_EMIT.await(5, TimeUnit.SECONDS)
                executionInput
            }.subscribeOn(Schedulers.boundedElastic())
        }
    }

    @Singleton
    @Requires(property = "spec.customizer", value = "thread")
    static class ThreadCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            return Mono.fromFuture(onceAllowed { executionInput })
        }
    }

    /**
     * Gives a value on a thread of its own once the test allows it.
     */
    static <T> CompletableFuture<T> onceAllowed(Supplier<T> value) {
        CompletableFuture<T> future = new CompletableFuture<>()
        Thread.start {
            ASYNC_EMIT.await(5, TimeUnit.SECONDS)
            future.complete(value.get())
        }
        return future
    }

    @Singleton
    @Requires(property = "spec.customizer", value = "passthrough")
    static class CapturingCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            LAST_INPUT.set(executionInput)
            return Publishers.just(executionInput)
        }
    }

    /**
     * Records the schema for the input as the instrumentation does for an execution, right before it asks for its document.
     */
    static ExecutionInput recorded(ExecutionInput input, GraphQLSchema schema) {
        CachingPreparsedDocumentProvider.record(input, schema)
        return input
    }

}
