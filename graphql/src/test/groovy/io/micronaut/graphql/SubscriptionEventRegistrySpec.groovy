/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.graphql

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.DelegatingDataFetchingEnvironment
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
import org.dataloader.BatchLoader
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderOptions
import org.dataloader.DataLoaderRegistry
import org.dataloader.stats.SimpleStatisticsCollector
import org.dataloader.stats.StatisticsCollector
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * What sees the data loader registry of an event of a subscription, and what the registry of the
 * operation says of the events.
 */
class SubscriptionEventRegistrySpec extends Specification {

    static final String SPEC = "SubscriptionEventRegistrySpec"

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "an error handler gets the loader that the resolver which failed #how registered"() {
        when:
        List<ExecutionResult> events = execute("subscription { tick { $field } }")

        then:
        events*.errors*.message == [["Failed with the loader of 1"], ["Failed with the loader of 2"]]

        where:
        how                 | field
        "at once"           | "failing"
        "on another thread" | "failingLater"
    }

    void "all that sees the environment of a field in an event sees the same registry, with #environment"() {
        given:
        Seen seen = context.getBean(Seen)
        seen.wrapping = wrapping

        when:
        execute("subscription { tick { failing } }")
        Map<String, DataLoaderRegistry> first = seen.registries["1"]
        Map<String, DataLoaderRegistry> second = seen.registries["2"]

        then:
        [first, second].every {
            it.keySet() == ["resolver", "error handler", "bean fetching", "bean fetcher", "own fetching", "own fetcher"] as Set
        }
        first.values().every { it.is(first.resolver) }
        second.values().every { it.is(second.resolver) }
        !first.resolver.is(second.resolver)
        !first.resolver.is(seen.operation)

        where:
        environment                                   | wrapping
        "the environment of GraphQL Java"             | false
        "an environment of the instrumentations' own" | true
    }

    void "the registry of the operation counts what the events load, with #collector"() {
        given:
        Seen seen = context.getBean(Seen)
        context.getBean(Loaders).collectors = collectors

        when:
        List<ExecutionResult> events = execute("subscription { tick { loaded added counted { batches } } }")

        then:
        events.every { it.errors.isEmpty() }

        and: "a batch of the operation itself, and two of each of the two events, in which the fields share the loads"
        seen.operation.statistics.loadCount == loads
        seen.operation.statistics.batchLoadCount == batches
        seen.operation.statistics.cacheHitCount == loads - batches

        and: "an event sees the same totals"
        events*.data*.tick*.counted*.batches == during

        and: "no loader of an event is left"
        seen.operation.dataLoaders == [seen.operation.getDataLoader("names")]

        where:
        collector                   | collectors                                    | loads | batches | during
        "a collector for each call" | { new SimpleStatisticsCollector() }           | 9     | 5       | [3, 5]
        "one collector"             | sharing(new ConcurrentHashMap<>())            | 9     | 5       | [3, 5]
        "no collector"              | null                                          | 0     | 0       | [0, 0]
    }

    /**
     * @return a function that gives the same collector for each name
     */
    private static Closure<StatisticsCollector> sharing(Map<String, StatisticsCollector> collectors) {
        return { String name -> collectors.computeIfAbsent(name) { new SimpleStatisticsCollector() } }
    }

    private List<ExecutionResult> execute(String document) {
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(document).build())
                .toCompletableFuture().get(5, TimeUnit.SECONDS)
        // one event at a time
        return Flux.from(result.getData() as Publisher<ExecutionResult>).limitRate(1).collectList().block(Duration.ofSeconds(5))
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Seen {
        volatile DataLoaderRegistry operation
        volatile boolean wrapping
        final Map<String, Map<String, DataLoaderRegistry>> registries = new ConcurrentHashMap<>()

        void add(String by, DataFetchingEnvironment environment) {
            if (environment.parentType.name == "Tick") {
                registries.computeIfAbsent(environment.<Map<String, String>> getSource().id) { new ConcurrentHashMap<>() }
                        .put(by, environment.dataLoaderRegistry)
            }
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Loaders implements DataLoaderRegistrar {
        volatile Closure<StatisticsCollector> collectors

        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            registry.register("names", loader("names"))
        }

        DataLoader<String, String> loader(String name) {
            BatchLoader<String, String> values = { List<String> keys -> CompletableFuture.completedFuture(keys) }
            def options = DataLoaderOptions.newOptions()
            Closure<StatisticsCollector> collectors = this.collectors
            if (collectors != null) {
                options.setStatisticsCollector({ collectors.call(name) } as Supplier<StatisticsCollector>)
            }
            return DataLoaderFactory.newDataLoader(name, values, options.build())
        }
    }

    /**
     * Notes the registry of each field, and can give the data fetchers an environment of its own.
     */
    static class SeeingInstrumentation extends SimplePerformantInstrumentation {
        private final String name
        private final Seen seen

        SeeingInstrumentation(String name, Seen seen) {
            this.name = name
            this.seen = seen
        }

        @Override
        FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            seen.add(name + " fetching", parameters.environment)
            return super.beginFieldFetching(parameters, state)
        }

        @Override
        DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters,
                                             InstrumentationState state) {
            return { DataFetchingEnvironment environment ->
                seen.add(name + " fetcher", environment)
                dataFetcher.get(seen.wrapping ? new DelegatingDataFetchingEnvironment(environment) : environment)
            } as DataFetcher
        }
    }

    @Factory
    @Requires(property = "spec.name", value = SPEC)
    static class Beans {

        @Singleton
        SeeingInstrumentation instrumentation(Seen seen) {
            return new SeeingInstrumentation("bean", seen)
        }

        @Bean
        @Singleton
        GraphQL graphQL(Seen seen, Loaders loaders) {
            def types = new SchemaParser().parse("""
                type Query { hello: String }
                type Subscription { tick: Tick }
                type Tick { failing: String, failingLater: String, loaded: String, added: String, counted: Counted }
                type Counted { batches: Int }
            """)
            Closure<DataLoader<String, String>> own = { DataFetchingEnvironment environment ->
                environment.dataLoaderRegistry.computeIfAbsent("own") { loaders.loader("own") }
                environment.getDataLoader("own")
            }
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription").dataFetcher("tick", { DataFetchingEnvironment environment ->
                        seen.operation = environment.dataLoaderRegistry
                        environment.getDataLoader("names").load("operation")
                        Flux.just([id: "1"], [id: "2"])
                    } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Tick")
                            .dataFetcher("failing", { DataFetchingEnvironment environment ->
                                seen.add("resolver", environment)
                                own(environment).prime("event", environment.<Map<String, String>> getSource().id)
                                throw new TickException()
                            } as DataFetcher)
                            .dataFetcher("failingLater", { DataFetchingEnvironment environment ->
                                own(environment).prime("event", environment.<Map<String, String>> getSource().id)
                                CompletableFuture.supplyAsync { throw new TickException() }
                            } as DataFetcher)
                            .dataFetcher("loaded", { DataFetchingEnvironment environment ->
                                environment.getDataLoader("names").load("event")
                            } as DataFetcher)
                            .dataFetcher("added", { DataFetchingEnvironment environment ->
                                own(environment).load("event")
                            } as DataFetcher)
                            // completes once both loads of its level are dispatched
                            .dataFetcher("counted", { DataFetchingEnvironment environment ->
                                environment.getDataLoader("names").load("event").thenCombine(own(environment).load("event")) { a, b -> [:] }
                            } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Counted").dataFetcher("batches", { DataFetchingEnvironment environment ->
                        environment.dataLoaderRegistry.statistics.batchLoadCount as int
                    } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(types, wiring))
                    .instrumentation(new SeeingInstrumentation("own", seen))
                    .build()
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class TickErrors {
        private final Seen seen

        TickErrors(Seen seen) {
            this.seen = seen
        }

        @GraphQLError
        graphql.GraphQLError failed(TickException exception, DataFetchingEnvironment environment) {
            seen.add("error handler", environment)
            DataLoader<String, String> own = environment.getDataLoader("own")
            return graphql.GraphQLError.newError()
                    .message(own == null ? "Failed without a loader" : "Failed with the loader of " + own.getIfCompleted("event").get().join())
                    .build()
        }
    }

    static class TickException extends RuntimeException {
    }
}
