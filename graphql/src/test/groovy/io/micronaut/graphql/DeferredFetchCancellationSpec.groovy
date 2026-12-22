package io.micronaut.graphql

import graphql.GraphQL
import graphql.GraphQLError
import graphql.incremental.DelayedIncrementalPartialResult
import graphql.incremental.IncrementalExecutionResult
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
import reactor.core.Disposable
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Cancelling the incremental payloads of an operation, or its timing out while a deferred
 * fragment is fetched, cancels the pending values of the deferred fragment's data fetchers.
 */
class DeferredFetchCancellationSpec extends Specification {

    static final AtomicReference<CompletableFuture<String>> PENDING = new AtomicReference<>()
    static volatile CountDownLatch STARTED = new CountDownLatch(1)

    @AutoCleanup
    ApplicationContext context

    def setup() {
        PENDING.set(null)
        STARTED = new CountDownLatch(1)
    }

    void "the pending value of a deferred fragment is cancelled when #description"() {
        given:
        Map<String, Object> properties = ["spec.name": DeferredFetchCancellationSpec.simpleName,
                                          "graphql.execution.incremental.enabled": true]
        if (timeout != null) {
            properties["graphql.execution.timeout"] = timeout
        }
        context = ApplicationContext.run(properties)

        when:
        IncrementalExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder('{ fast ... @defer(label: "later") { slow } }').incrementalDelivery(true).build())
                .toCompletableFuture().get(5, TimeUnit.SECONDS) as IncrementalExecutionResult
        Disposable subscription = Flux.from(result.incrementalItemPublisher).subscribe()
        assert STARTED.await(5, TimeUnit.SECONDS)
        if (timeout == null) {
            subscription.dispose()
        }

        then:
        result.data == [fast: "fast"]
        new PollingConditions(timeout: 5).eventually {
            assert PENDING.get().cancelled
        }

        cleanup:
        subscription?.dispose()

        where:
        description                       | timeout
        "its payloads are cancelled"      | null
        "the operation times out"         | "500ms"
    }

    void "the pending value of a deferred fragment is cancelled when the error of another cannot be resolved"() {
        given:
        context = ApplicationContext.run(["spec.name": DeferredFetchCancellationSpec.simpleName,
                                          "spec.resolver": "failing",
                                          "graphql.execution.incremental.enabled": true])
        CompletableFuture<Throwable> failure = new CompletableFuture<>()

        when:
        IncrementalExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder('{ fast ... @defer(label: "later") { slow } ... @defer(label: "failing") { failing } }')
                        .incrementalDelivery(true).build())
                .toCompletableFuture().get(5, TimeUnit.SECONDS) as IncrementalExecutionResult
        Flux.from(result.incrementalItemPublisher).subscribe({ }, { failure.complete(it) })

        then:
        StreamErrors.unwrap(failure.get(5, TimeUnit.SECONDS)) instanceof NoClassDefFoundError
        new PollingConditions(timeout: 5).eventually {
            assert PENDING.get().cancelled
        }
    }

    @Singleton
    @Requires(property = "spec.resolver", value = "failing")
    static class FailingResolver implements GraphQLExceptionResolver {
        @Override
        GraphQLError resolve(Throwable exception, GraphQLError error) {
            throw new NoClassDefFoundError("example/Resolver")
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "DeferredFetchCancellationSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("fast", { "fast" } as DataFetcher)
                            .dataFetcher("failing", { throw new IllegalStateException("failed") } as DataFetcher)
                            .dataFetcher("slow", {
                                CompletableFuture<String> future = new CompletableFuture<>()
                                PENDING.set(future)
                                STARTED.countDown()
                                future
                            } as DataFetcher))
                    .build()
            def registry = new SchemaParser().parse("type Query { fast: String, slow: String, failing: String }")
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
