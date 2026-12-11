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
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Function

class DefaultGraphQLExecutorSpec extends Specification {

    static final AtomicInteger FETCHES = new AtomicInteger()
    static final AtomicInteger MUTATIONS = new AtomicInteger()
    static final AtomicInteger INSTANCES = new AtomicInteger()
    static final AtomicInteger CUSTOMIZED = new AtomicInteger()
    static final AtomicReference<ExecutionInput> LAST_INPUT = new AtomicReference<>()
    static volatile CountDownLatch PENDING_STARTED = new CountDownLatch(1)

    @AutoCleanup
    ApplicationContext context

    def setup() {
        FETCHES.set(0)
        MUTATIONS.set(0)
        INSTANCES.set(0)
        CUSTOMIZED.set(0)
        LAST_INPUT.set(null)
        PENDING_STARTED = new CountDownLatch(1)
    }

    void "a subclass of the default customizer is invoked"() {
        given:
        start("subclass")

        when:
        ExecutionResult result = execute(GraphQLRequest.builder("{ hello }").build())

        then:
        result.data == [hello: "world"]
        CUSTOMIZED.get() == 1
    }

    void "a customizer that completes empty stops the request before execution"() {
        given:
        start("empty")

        when:
        ExecutionResult result = execute(GraphQLRequest.builder("{ hello }").build())

        then:
        !result.dataPresent
        result.errors[0].message == "The request was not executed"
        FETCHES.get() == 0
    }

    void "cancelling the result with a customizer installed cancels the execution in progress"() {
        given:
        start("passthrough")

        when:
        CompletableFuture<ExecutionResult> result = executor().execute(GraphQLRequest.builder("{ pending }").build()).toCompletableFuture()
        PENDING_STARTED.await(5, TimeUnit.SECONDS)
        result.cancel(false)

        then:
        LAST_INPUT.get().cancelled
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
        CachingPreparsedDocumentProvider cache = new CachingPreparsedDocumentProvider(10)
        AtomicInteger parses = new AtomicInteger()
        Function<ExecutionInput, PreparsedDocumentEntry> parse = { ExecutionInput input ->
            parses.incrementAndGet()
            new PreparsedDocumentEntry(Parser.parse(input.query))
        }
        ParserOptions lax = ParserOptions.newParserOptions().maxTokens(1000).build()
        ParserOptions strict = ParserOptions.newParserOptions().maxTokens(10).build()
        def input = { Map<Object, Object> context ->
            ExecutionInput.newExecutionInput().query("{ hello }").graphQLContext(context).build()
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

        when:
        cache.getDocumentAsync(input([(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT): { true }]), parse).join()
        cache.getDocumentAsync(input([(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT): { true }]), parse).join()

        then: "a request that picks its own rules is never cached"
        parses.get() == 4
        cache.size() == 2
    }

    private void start(String customizer) {
        context = ApplicationContext.run(["spec.name": DefaultGraphQLExecutorSpec.simpleName, "spec.customizer": customizer])
    }

    private GraphQLExecutor executor() {
        return context.getBean(GraphQLExecutor)
    }

    private ExecutionResult execute(GraphQLRequest request) {
        return executor().execute(request).toCompletableFuture().get(5, TimeUnit.SECONDS)
    }

    @Factory
    @Requires(property = "spec.name", value = "DefaultGraphQLExecutorSpec")
    static class PrototypeFactory {

        @Bean
        @Prototype
        GraphQL graphQL() {
            INSTANCES.incrementAndGet()
            def registry = new SchemaParser().parse("""
                type Query { hello: String, pending: String }
                type Mutation { bump: Int }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { FETCHES.incrementAndGet(); "world" } as DataFetcher)
                            .dataFetcher("pending", { PENDING_STARTED.countDown(); new CompletableFuture<String>() } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                            .dataFetcher("bump", { MUTATIONS.incrementAndGet() } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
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
    @Requires(property = "spec.customizer", value = "passthrough")
    static class CapturingCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            LAST_INPUT.set(executionInput)
            return Publishers.just(executionInput)
        }
    }
}
