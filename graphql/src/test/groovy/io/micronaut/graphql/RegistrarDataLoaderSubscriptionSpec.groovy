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
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.annotation.Subscription
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer
import jakarta.inject.Singleton
import org.dataloader.BatchLoader
import org.dataloader.CacheMap
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderOptions
import org.dataloader.DataLoaderRegistry
import org.dataloader.ValueCache
import org.reactivestreams.Publisher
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
        }
    }

    @Introspected
    static record Item(String id) {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query { hello: String }
                type Subscription { item: Item }
                type Item { price: Int, stock: Int, cached: Int, kept: Int, gate: Item }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        volatile Sinks.Many<Item> events
        final Map<String, CompletableFuture<Item>> gate = new ConcurrentHashMap<>()
        final CountDownLatch blocked = new CountDownLatch(1)
        final CountDownLatch release = new CountDownLatch(1)

        @Query
        String hello() {
            return "x"
        }

        @Subscription
        Publisher<Item> item() {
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
    }
}
