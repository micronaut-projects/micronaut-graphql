package io.micronaut.graphql

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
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
import io.micronaut.graphql.annotation.GraphQLError
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SubscriptionErrorEnvironmentsSpec extends Specification {

    static final AtomicReference<GraphQLContext> CONTEXT = new AtomicReference<>()

    @AutoCleanup
    ApplicationContext context

    def setup() {
        CONTEXT.set(null)
    }

    void "a subscription event that has more errors than the limit forgets the environments of those it drops"() {
        given:
        context = ApplicationContext.run(["spec.name": SubscriptionErrorEnvironmentsSpec.simpleName,
                                          "graphql.execution.limits.max-errors": "1"])

        when:
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("subscription { tick { a b c } }").build())
                .toCompletableFuture().get(5, TimeUnit.SECONDS)
        List<Integer> recorded = []
        List<ExecutionResult> events = Flux.from(result.getData() as Publisher<ExecutionResult>)
                .doOnNext { recorded << environments().size() }
                .collectList()
                .block(Duration.ofSeconds(5))

        then: "each event reports the error it keeps, and the environments of the others are forgotten"
        events.size() == 3
        events.every { event ->
            event.errors*.message == ["Failed a", "2 more errors were dropped: a result reports at most 1"]
        }
        recorded == [0, 0, 0]
        environments().size() == 0
    }

    private static FetchEnvironments environments() {
        return CONTEXT.get().get(FetchEnvironments.KEY) as FetchEnvironments
    }

    @Factory
    @Requires(property = "spec.name", value = "SubscriptionErrorEnvironmentsSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                type Query { hello: String }
                type Subscription { tick: Tick }
                type Tick { a: String, b: String, c: String }
            """)
            DataFetcher failing = { DataFetchingEnvironment environment ->
                throw new TickException(environment.field.name)
            } as DataFetcher
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("tick", { DataFetchingEnvironment environment ->
                                CONTEXT.set(environment.graphQlContext)
                                Flux.just([:], [:], [:])
                            } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Tick")
                            .dataFetcher("a", failing)
                            .dataFetcher("b", failing)
                            .dataFetcher("c", failing))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "SubscriptionErrorEnvironmentsSpec")
    static class TickErrors {

        @GraphQLError
        graphql.GraphQLError failed(TickException exception, DataFetchingEnvironment environment) {
            return graphql.GraphQLError.newError().message("Failed " + environment.field.name).build()
        }
    }

    static class TickException extends RuntimeException {
        TickException(String field) {
            super(field)
        }
    }
}
