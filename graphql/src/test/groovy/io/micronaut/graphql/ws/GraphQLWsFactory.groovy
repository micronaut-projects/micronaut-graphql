package io.micronaut.graphql.ws

import graphql.GraphQL
import graphql.GraphQLContext
import graphql.schema.Coercing
import graphql.schema.GraphQLScalarType
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.websocket.WebSocketSession
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux

import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger

@Factory
class GraphQLWsFactory {

    static final AtomicInteger CANCELLED = new AtomicInteger()

    @Bean
    @Requires(env = ["websocket"])
    GraphQL graphQL() {
        SchemaParser schemaParser = new SchemaParser()
        SchemaGenerator schemaGenerator = new SchemaGenerator()

        TypeDefinitionRegistry typeRegistry = schemaParser.parse(new InputStreamReader(
                getClass().getResourceAsStream("/websocket.graphql")))

        RuntimeWiring runtimeWiring = RuntimeWiring.newRuntimeWiring()
                .type(TypeRuntimeWiring.newTypeWiring("QueryRoot").dataFetcher("foo", new Foo()))
                .type(TypeRuntimeWiring.newTypeWiring("QueryRoot").dataFetcher("error", new Error()))
                .type(TypeRuntimeWiring.newTypeWiring("QueryRoot").dataFetcher("partial", new Error()))
                .type(TypeRuntimeWiring.newTypeWiring("QueryRoot").dataFetcher("unencodable", { env -> new Unencodable() } as DataFetcher))
                .type(TypeRuntimeWiring.newTypeWiring("QueryRoot").dataFetcher("connection", { DataFetchingEnvironment env ->
                    Map payload = env.graphQlContext.get(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY)
                    WebSocketSession session = env.graphQlContext.get(GraphQLWsConnectionInterceptor.SESSION_CONTEXT_KEY)
                    assert session.open
                    return payload?.get("token") + "/" + env.graphQlContext.get("user")
                } as DataFetcher))
                .scalar(GraphQLScalarType.newScalar()
                        .name("Unencodable")
                        .coercing(new Coercing<Object, Object>() {
                            @Override
                            Object serialize(Object dataFetcherResult, GraphQLContext context, Locale locale) {
                                // a value the JSON encoder of the WebSocket cannot write
                                return dataFetcherResult
                            }
                        })
                        .build())
                .type(TypeRuntimeWiring.newTypeWiring("MutationRoot").dataFetcher("change", new Change()))
                .type(TypeRuntimeWiring.newTypeWiring("SubscriptionRoot").dataFetcher("counter", new Counter()))
                .type(TypeRuntimeWiring.newTypeWiring("SubscriptionRoot").dataFetcher("strict", { env -> Flux.just(1, 2, 3) } as DataFetcher))
                .type(TypeRuntimeWiring.newTypeWiring("SubscriptionRoot").dataFetcher("lenient", { env -> Flux.just(1, 2, 3) } as DataFetcher))
                .type(TypeRuntimeWiring.newTypeWiring("Event").dataFetcher("number", { DataFetchingEnvironment env ->
                    if (env.source == 2) {
                        throw new IllegalStateException("the cause")
                    }
                    return env.source
                } as DataFetcher))
                .type(TypeRuntimeWiring.newTypeWiring("SubscriptionRoot").dataFetcher("failing", { env ->
                    // a source whose events fail with an HTTP status, as a client of another service may
                    Flux.just(1).concatWith(Flux.error(new io.micronaut.http.exceptions.HttpStatusException(
                            io.micronaut.http.HttpStatus.BAD_GATEWAY, "upstream detail")))
                } as DataFetcher))
                .build()

        return GraphQL
                .newGraphQL(schemaGenerator.makeExecutableSchema(typeRegistry, runtimeWiring))
                .build()
    }

    class Foo implements DataFetcher<String> {
        @Override
        String get(DataFetchingEnvironment environment) throws Exception {
            return "bar"
        }
    }

    class Error implements DataFetcher<String> {
        @Override
        String get(DataFetchingEnvironment environment) throws Exception {
            throw new InstantiationException("No error present")
        }
    }

    class Change implements DataFetcher<Values> {
        private Values values = new Values()

        @Override
        Values get(DataFetchingEnvironment environment) throws Exception {
            String newValue = environment.getArgument("newValue")
            return values.change(newValue)
        }

        class Values {
            private List<String> old = []
            private String current = "Value_A"

            List<String> getOld() {
                return old
            }

            String getCurrent() {
                return current
            }

            Values change(String current) {
                old.add(this.current)
                this.current = current
                return this
            }
        }
    }

    class Counter implements DataFetcher<Publisher<Integer>> {
        @Override
        Publisher<Integer> get(DataFetchingEnvironment environment) throws Exception {
            return Flux.range(0, 3)
                    .delayElements(Duration.ofSeconds(1))
                    .doOnCancel { CANCELLED.incrementAndGet() }
        }
    }
}

class Unencodable {
    String getValue() {
        throw new IllegalStateException("Cannot be encoded")
    }
}
