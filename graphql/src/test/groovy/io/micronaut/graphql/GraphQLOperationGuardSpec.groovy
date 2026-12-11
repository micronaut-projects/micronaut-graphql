package io.micronaut.graphql

import graphql.ExecutionInput
import graphql.GraphQL
import graphql.language.OperationDefinition
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Primary
import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.MutableHttpResponse
import io.micronaut.http.client.HttpClient
import io.micronaut.http.uri.UriBuilder
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.atomic.AtomicInteger

class GraphQLOperationGuardSpec extends Specification {

    static final AtomicInteger MUTATIONS = new AtomicInteger()

    @Shared
    @AutoCleanup
    EmbeddedServer embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name": GraphQLOperationGuardSpec.simpleName])

    @Shared
    @AutoCleanup
    HttpClient httpClient = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.URL)

    def setup() {
        MUTATIONS.set(0)
    }

    void "a GET query that a customizer turns into a mutation is not executed"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.GET(UriBuilder.of("/graphql")
                .queryParam("query", "{ foo }")
                .build())
                .header("X-Rewrite", "mutation { bump }"), String)

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.METHOD_NOT_ALLOWED
        e.response.header(HttpHeaders.ALLOW) == "POST"
        e.response.getBody(String).get().contains("cannot execute a mutation")
        MUTATIONS.get() == 0
    }

    void "a GET query executes"() {
        when:
        Map response = httpClient.toBlocking().retrieve(HttpRequest.GET(UriBuilder.of("/graphql")
                .queryParam("query", "{ foo }")
                .build()), Map)

        then:
        response.data == [foo: "bar"]
    }

    void "a POST mutation executes"() {
        when:
        Map response = httpClient.toBlocking().retrieve(HttpRequest.POST("/graphql", [query: "mutation { bump }"])
                .contentType(MediaType.APPLICATION_JSON_TYPE), Map)

        then:
        response.data == [bump: 1]
        MUTATIONS.get() == 1
    }

    void "a GET query that a customizer replaces with a new input and context is not executed"() {
        when:
        httpClient.toBlocking().exchange(HttpRequest.GET(UriBuilder.of("/graphql")
                .queryParam("query", "{ foo }")
                .build())
                .header("X-Replace", "mutation { bump }"), String)

        then: "the restriction is applied to the input that is executed"
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.METHOD_NOT_ALLOWED
        e.response.getBody(String).get().contains("cannot execute a mutation")
        MUTATIONS.get() == 0
    }

    void "a request must allow an operation type, whatever the set: #allowed"() {
        when:
        GraphQLRequest.builder("{ foo }").allowedOperations(allowed)

        then:
        IllegalArgumentException e = thrown()
        e.message.contains("at least one operation type")

        where:
        allowed << [Set.of(), EnumSet.noneOf(OperationDefinition.Operation), [] as Set]
    }

    void "a request copies its allowed operation types, whatever the set"() {
        expect:
        GraphQLRequest.builder("{ foo }").allowedOperations(allowed).build().allowedOperations ==
                [OperationDefinition.Operation.QUERY] as Set

        where:
        allowed << [Set.of(OperationDefinition.Operation.QUERY), EnumSet.of(OperationDefinition.Operation.QUERY),
                    [OperationDefinition.Operation.QUERY] as Set]
    }

    void "the check is added once to an existing instrumentation"() {
        given:
        Instrumentation existing = new SimplePerformantInstrumentation()

        when:
        Instrumentation applied = OperationTypeInstrumentation.apply(existing)

        then:
        applied instanceof ChainedInstrumentation
        OperationTypeInstrumentation.apply(applied).is(applied)
        OperationTypeInstrumentation.apply(SimplePerformantInstrumentation.INSTANCE) instanceof OperationTypeInstrumentation
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLOperationGuardSpec")
    static class GuardFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                type Query { foo: String }
                type Mutation { bump: Int }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("foo", { "bar" } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation").dataFetcher("bump", { MUTATIONS.incrementAndGet() } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    @Singleton
    @Primary
    @Requires(property = "spec.name", value = "GraphQLOperationGuardSpec")
    static class RewritingCustomizer implements GraphQLExecutionInputCustomizer {

        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            String replace = httpRequest.headers.get("X-Replace")
            if (replace != null) {
                return Publishers.just(ExecutionInput.newExecutionInput().query(replace).build())
            }
            String rewrite = httpRequest.headers.get("X-Rewrite")
            if (rewrite == null) {
                return Publishers.just(executionInput)
            }
            return Publishers.just(executionInput.transform { it.query(rewrite) })
        }
    }
}
