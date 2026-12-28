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
import graphql.schema.DataFetchingEnvironment
import graphql.schema.PropertyDataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.annotation.Subscription
import io.micronaut.graphql.binding.RuntimeWiringConfigurer
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.dataloader.BatchLoader
import org.dataloader.BatchLoaderEnvironment
import org.dataloader.CacheMap
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderOptions
import org.dataloader.DataLoaderRegistry
import org.dataloader.ValueCache
import org.dataloader.instrumentation.DataLoaderInstrumentation
import org.dataloader.instrumentation.DataLoaderInstrumentationContext
import org.dataloader.stats.SimpleStatisticsCollector
import org.reactivestreams.Publisher
import reactor.core.Disposable
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.BlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class RegistrarDataLoaderSubscriptionSpec extends Specification {

    static final String SPEC = "RegistrarDataLoaderSubscriptionSpec"

    void "each event of a subscription loads the values of the registrars' loaders afresh"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        Registrar registrar = context.getBean(Registrar)
        Api api = context.getBean(Api)

        BlockingQueue<ExecutionResult> received = new LinkedBlockingQueue<>()
        List<Map<String, Object>> items = []

        when:
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("subscription { item { price stock cached kept } }").build())
                .toCompletableFuture().join()
        def subscription = Flux.from((Publisher<ExecutionResult>) result.getData()).subscribe { received.add(it) }
        [10, 20, 30].each {
            registrar.price = it
            // the same key in each event, sent once the previous event is complete
            api.events.tryEmitNext(new Item("1")).orThrow()
            ExecutionResult event = received.poll(5, TimeUnit.SECONDS)
            assert event != null && event.errors.isEmpty()
            items << event.<Map<String, Map<String, Object>>> getData().item
        }
        subscription.dispose()

        then:
        items*.price == [10, 20, 30]
        items*.stock == [11, 21, 31]
        // the two fields of an event still share a batch
        registrar.batches == [["price", "stock"]] * 3

        and: "a value cache, which may outlive the operation, is left as it is"
        items*.cached == [10, 10, 10]
        registrar.valueCache.clears.get() == 0

        and: "so is a cache map that the registrar chose"
        items*.kept == [10, 10, 10]

        cleanup:
        context.close()
    }

    void "an event loads afresh while an earlier one has a key that is yet to be dispatched"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        Registrar registrar = context.getBean(Registrar)
        Api api = context.getBean(Api)
        BlockingQueue<ExecutionResult> received = new LinkedBlockingQueue<>()
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("subscription { item { price gate { stock } } }").build())
                .toCompletableFuture().join()
        def subscription = Flux.from((Publisher<ExecutionResult>) result.getData()).subscribe { received.add(it) }

        when: "the first event loads its price, then another thread loads its stock, which stays undispatched while the resolver runs"
        registrar.price = 20
        def gate = new CompletableFuture<Item>()
        api.gate.put("1", gate)
        api.events.tryEmitNext(new Item("1")).orThrow()
        def level = new Thread({ gate.complete(new Item("1")) })
        level.start()

        then:
        api.blocked.await(5, TimeUnit.SECONDS)
        registrar.batches == [["price"]]

        when: "the second event arrives"
        registrar.price = 30
        api.events.tryEmitNext(new Item("2")).orThrow()

        then: "it loads its price again, before the first event is complete"
        new PollingConditions(timeout: 5).eventually {
            assert registrar.batches.count { it.contains("price") } == 2
        }
        received.isEmpty()

        when: "the first event completes, which the second one is held back for"
        api.release.countDown()
        ExecutionResult first = received.poll(5, TimeUnit.SECONDS)
        ExecutionResult second = received.poll(5, TimeUnit.SECONDS)

        then:
        first != null && first.errors.isEmpty()
        first.<Map<String, Map<String, Object>>> getData().item.price == 20
        second != null && second.errors.isEmpty()
        second.<Map<String, Map<String, Object>>> getData().item.price == 30

        cleanup:
        api.release.countDown()
        level?.join()
        subscription?.dispose()
        context.close()
    }

    void "an event does not get the value that an earlier one loads after it has begun, with #mode dispatching and #configuration"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC] + configuration)
        Registrar registrar = context.getBean(Registrar)
        Api api = context.getBean(Api)
        BlockingQueue<ExecutionResult> received = new LinkedBlockingQueue<>()
        def first = new CompletableFuture<Item>()
        def second = new CompletableFuture<Item>()
        api.gate.putAll(["1": first, "2": second])
        def subscription = subscribe(context, "subscription { item { gate { late own kept } } }", received, mode)

        when: "both events wait for their parent field"
        registrar.price = 20
        api.events.tryEmitNext(new Item("1")).orThrow()
        api.events.tryEmitNext(new Item("2")).orThrow()

        and: "the nested fields of the first one load, now that the second one has begun"
        first.complete(new Item("1"))
        ExecutionResult one = received.poll(5, TimeUnit.SECONDS)

        and: "those of the second one load the same keys"
        registrar.price = 30
        second.complete(new Item("2"))
        ExecutionResult two = received.poll(5, TimeUnit.SECONDS)

        then: "a cache map that the registrar chose is still shared"
        gate(one) == [late: 20, own: 20, kept: 20]
        gate(two) == [late: 30, own: 30, kept: 20]

        and: "the options of the loader hold for both events"
        registrar.lateBatches.get() == 2
        registrar.statistics.statistics.batchLoadCount == 2

        when: "a third event comes, once the others are complete"
        registrar.price = 40
        api.events.tryEmitNext(new Item("3")).orThrow()

        then:
        gate(received.poll(5, TimeUnit.SECONDS)) == [late: 40, own: 40, kept: 20]

        cleanup:
        subscription?.dispose()
        context.close()

        where: "also with a field timeout, which wraps the data fetchers that see the loaders of the event"
        mode        | configuration
        "level"     | [:]
        "chaining"  | [:]
        "exhausted" | [:]
        "level"     | ["graphql.execution.field-timeout": "30s"]
    }

    void "a load that its resolver does not wait for completes once its event ends, with #mode dispatching"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        Api api = context.getBean(Api)
        context.getBean(Registrar).price = 20
        def first = new CompletableFuture<Item>()
        api.gate.put("1", first)
        def subscription = subscribe(context, "subscription { item { aside gate { id } } }", new LinkedBlockingQueue<>(), mode)

        when: "the first event is still being executed when the second one ends"
        api.events.tryEmitNext(new Item("1")).orThrow()
        api.events.tryEmitNext(new Item("2")).orThrow()

        then:
        api.aside("2").get(5, TimeUnit.SECONDS) == 20

        when:
        first.complete(new Item("1"))

        then:
        api.aside("1").get(5, TimeUnit.SECONDS) == 20

        cleanup:
        subscription?.dispose()
        context.close()

        where:
        mode << ["level", "chaining", "exhausted"]
    }

    void "events that come one at a time are all executed alike"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        Api api = context.getBean(Api)
        context.getBean(Registrar).price = 20

        and: "a source that gives an event as soon as it is asked for"
        api.source = Flux.range(1, 5).map { new Item("$it") }

        when: "each event is asked for as the previous one is given, and its batch completes on another thread"
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("subscription { item { primed } }").build())
                .toCompletableFuture().get(5, TimeUnit.SECONDS)
        def events = Flux.from((Publisher<ExecutionResult>) result.getData()).limitRate(1).collectList().toFuture()

        then: "what is primed through a reference that was kept reaches none of them"
        events.get(10, TimeUnit.SECONDS)*.data*.item*.primed == [20] * 5

        cleanup:
        context.close()
    }

    void "an event does not get a value that an earlier one read before it began"() {
        given: "a loader that does not batch, and so caches a value once its batch function has returned"
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        Registrar registrar = context.getBean(Registrar)
        Api api = context.getBean(Api)
        BlockingQueue<ExecutionResult> received = new LinkedBlockingQueue<>()
        def first = new CompletableFuture<Item>()
        def second = new CompletableFuture<Item>()
        api.gate.putAll(["1": first, "2": second])
        def subscription = subscribe(context, "subscription { item { gate { immediate } } }", received)

        when: "the batch function has read the value for the first event, and has yet to return it"
        registrar.price = 20
        api.events.tryEmitNext(new Item("1")).orThrow()
        def level = new Thread({ first.complete(new Item("1")) })
        level.start()

        then:
        registrar.read.await(5, TimeUnit.SECONDS)

        when: "the value changes and the second event begins, before the first one caches what it read"
        registrar.price = 30
        api.events.tryEmitNext(new Item("2")).orThrow()
        registrar.giveBack.countDown()
        ExecutionResult one = received.poll(5, TimeUnit.SECONDS)
        second.complete(new Item("2"))
        ExecutionResult two = received.poll(5, TimeUnit.SECONDS)

        then:
        gate(one) == [immediate: 20]
        gate(two) == [immediate: 30]

        cleanup:
        registrar.giveBack.countDown()
        level?.join(5000)
        subscription?.dispose()
        context.close()
    }

    private static Disposable subscribe(ApplicationContext context, String document, BlockingQueue<ExecutionResult> received,
                                        String mode = "level") {
        GraphQLRequest request = GraphQLRequest.builder(document).build()
        if (mode != "level") {
            request.configureExecutionInput { input ->
                def config = GraphQL.unusualConfiguration(input).dataloaderConfig()
                if (mode == "chaining") {
                    config.enableDataLoaderChaining(true)
                } else {
                    config.enableDataLoaderExhaustedDispatching(true)
                }
            }
        }
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(request).toCompletableFuture().get(5, TimeUnit.SECONDS)
        return Flux.from((Publisher<ExecutionResult>) result.getData()).subscribe { received.add(it) }
    }

    private static Map<String, Object> gate(ExecutionResult event) {
        assert event != null && event.errors.isEmpty()
        return event.<Map<String, Map<String, Map<String, Object>>>> getData().item.gate
    }

    static class RecordingValueCache implements ValueCache<String, Integer> {
        final Map<String, Integer> values = new ConcurrentHashMap<>()
        final AtomicInteger clears = new AtomicInteger()

        @Override
        CompletableFuture<Integer> get(String key) {
            Integer value = values.get(key)
            return value == null ? CompletableFuture.failedFuture(new NoSuchElementException(key))
                    : CompletableFuture.completedFuture(value)
        }

        @Override
        CompletableFuture<Integer> set(String key, Integer value) {
            values.put(key, value)
            return CompletableFuture.completedFuture(value)
        }

        @Override
        CompletableFuture<Void> delete(String key) {
            values.remove(key)
            return CompletableFuture.completedFuture(null)
        }

        @Override
        CompletableFuture<Void> clear() {
            clears.incrementAndGet()
            values.clear()
            return CompletableFuture.completedFuture(null)
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Registrar implements DataLoaderRegistrar {
        volatile int price
        final List<List<String>> batches = new CopyOnWriteArrayList<>()
        final RecordingValueCache valueCache = new RecordingValueCache()
        final CacheMap<Object, Integer> keptValues = CacheMap.simpleMap()
        final AtomicInteger lateBatches = new AtomicInteger()
        final CountDownLatch read = new CountDownLatch(1)
        final CountDownLatch giveBack = new CountDownLatch(1)
        final SimpleStatisticsCollector statistics = new SimpleStatisticsCollector()
        volatile DataLoader<String, Integer> held

        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            BatchLoader<String, Integer> values = { List<String> keys ->
                batches.add(keys.toSorted())
                CompletableFuture.completedFuture(keys.collect { it == "stock" ? price + 1 : price })
            }
            registry.register("values", DataLoaderFactory.newDataLoader(values))
            BatchLoader<String, Integer> cached = { List<String> keys ->
                CompletableFuture.completedFuture(keys.collect { price })
            }
            registry.register("cache", DataLoaderFactory.newDataLoader(cached,
                    DataLoaderOptions.newOptions().setValueCache(valueCache).build()))
            registry.register("kept", DataLoaderFactory.newDataLoader(cached,
                    DataLoaderOptions.newOptions().setCacheMap(keptValues).build()))
            registry.register("late", DataLoaderFactory.newDataLoader(cached, DataLoaderOptions.newOptions()
                    .setStatisticsCollector { statistics }
                    .setInstrumentation(new DataLoaderInstrumentation() {
                        @Override
                        DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> loader, List<?> keys,
                                                                                   BatchLoaderEnvironment environment) {
                            lateBatches.incrementAndGet()
                            return null
                        }
                    }).build()))
            BatchLoader<String, Integer> slow = { List<String> keys ->
                CompletableFuture.supplyAsync({ keys.collect { price } }, CompletableFuture.delayedExecutor(10, TimeUnit.MILLISECONDS))
            }
            held = DataLoaderFactory.newDataLoader("slow", slow)
            registry.register("slow", held)
            BatchLoader<String, Integer> immediate = { List<String> keys ->
                int value = price
                if (read.count > 0) {
                    read.countDown()
                    giveBack.await(10, TimeUnit.SECONDS)
                }
                CompletableFuture.completedFuture(keys.collect { value })
            }
            registry.register("immediate", DataLoaderFactory.newDataLoader(immediate,
                    DataLoaderOptions.newOptions().setBatchingEnabled(false).build()))
        }
    }

    @Introspected
    static record Item(String id) {
        // GraphQL Java gives the environment to a getter that takes it, and takes its data fetcher for a trivial one
        Object getOwn(DataFetchingEnvironment environment) {
            return environment.getDataLoader("late").load("late")
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer, RuntimeWiringConfigurer {
        @Override
        void configure(RuntimeWiring.Builder builder) {
            builder.type(TypeRuntimeWiring.newTypeWiring("Item").dataFetcher("own", new PropertyDataFetcher("own")))
        }

        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query { hello: String }
                type Subscription { item: Item }
                type Item { id: String, own: Int, aside: String, primed: Int, price: Int, stock: Int, cached: Int, kept: Int, late: Int, immediate: Int, gate: Item }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Inject
        Registrar registrar
        volatile Sinks.Many<Item> events
        volatile Publisher<Item> source
        private final Map<String, CompletableFuture<Integer>> loadedAside = new ConcurrentHashMap<>()
        final Map<String, CompletableFuture<Item>> gate = new ConcurrentHashMap<>()
        final CountDownLatch blocked = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)

        CompletableFuture<Integer> aside(String id) {
            // the resolver may run on another thread, after the test asks for it
            return loadedAside.computeIfAbsent(id) { new CompletableFuture<>() }
        }

        @Query
        String hello() {
            return "x"
        }

        @Subscription
        Publisher<Item> item() {
            if (source != null) {
                return source
            }
            events = Sinks.many().unicast().onBackpressureBuffer()
            return events.asFlux()
        }

        @Field
        CompletionStage<Item> gate(@Source Item item) {
            return gate.getOrDefault(item.id(), CompletableFuture.completedFuture(item))
        }

        @Field
        CompletionStage<Integer> price(@Source Item item, DataLoader<String, Integer> values) {
            return values.load("price")
        }

        @Field
        CompletionStage<Integer> stock(@Source Item item, DataLoader<String, Integer> values) {
            CompletionStage<Integer> stock = values.load("stock")
            if (item.id() == "1" && !gate.isEmpty()) {
                blocked.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
            return stock
        }

        @Field
        CompletionStage<Integer> cached(@Source Item item, DataLoader<String, Integer> cache) {
            return cache.load("cached")
        }

        @Field
        CompletionStage<Integer> kept(@Source Item item, DataLoader<String, Integer> kept) {
            return kept.load("kept")
        }

        @Field
        CompletionStage<Integer> late(@Source Item item, DataLoader<String, Integer> late) {
            return late.load("late")
        }

        @Field
        String aside(@Source Item item, DataLoader<String, Integer> late) {
            late.load("aside").thenAccept { aside(item.id()).complete(it) }
            return "loading"
        }

        @Field
        CompletionStage<Integer> primed(@Source Item item, DataLoader<String, Integer> slow) {
            registrar.held.prime("primed", -1)
            return slow.load("primed")
        }

        @Field
        CompletionStage<Integer> immediate(@Source Item item, DataLoader<String, Integer> immediate) {
            return immediate.load("immediate")
        }
    }
}
