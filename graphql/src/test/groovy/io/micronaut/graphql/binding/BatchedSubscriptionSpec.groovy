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
package io.micronaut.graphql.binding

import graphql.ExecutionResult
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.DataLoaderRegistrar
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.annotation.Subscription
import jakarta.inject.Singleton
import org.dataloader.DataLoaderRegistry
import org.reactivestreams.Publisher
import reactor.core.Disposable
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.BlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BatchedSubscriptionSpec extends Specification {

    static final String SPEC = "BatchedSubscriptionSpec"

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "each event of a subscription loads the batched fields of equal objects afresh"() {
        given:
        Api api = context.getBean(Api)
        Registrar registrar = context.getBean(Registrar)

        BlockingQueue<ExecutionResult> received = new LinkedBlockingQueue<>()
        List<Object> values = []

        when:
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("subscription { items { id value } }").build())
                .toCompletableFuture().join()
        Disposable subscription = Flux.from((Publisher<ExecutionResult>) result.getData()).subscribe { received.add(it) }
        3.times {
            // an equal object in each event, sent once the previous event is complete
            api.events.tryEmitNext(new Item("1")).orThrow()
            ExecutionResult event = received.poll(5, TimeUnit.SECONDS)
            assert event != null && event.errors.isEmpty()
            values << event.<Map<String, Map<String, Object>>> getData().items.value
        }
        subscription.dispose()

        then:
        values == ["1:1", "1:2", "1:3"]
        // nothing stays cached once an event is complete, since the loader is that of the event
        registrar.registry.getDataLoader("Item.value") == null
    }

    void "a query still caches the batched fields of equal objects"() {
        given:
        Api api = context.getBean(Api)
        int before = api.batches.get()

        when:
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("{ twice { id value } }").build())
                .toCompletableFuture().join()

        then:
        result.errors.isEmpty()
        result.<Map<String, List<Map<String, Object>>>> getData().twice*.value.toSet().size() == 1
        api.batches.get() == before + 1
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
                type Query { twice: [Item] }
                type Subscription { items: Item }
                type Item { id: ID, value: String }
            """))
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Registrar implements DataLoaderRegistrar {
        volatile DataLoaderRegistry registry

        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            this.registry = registry
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {

        final AtomicInteger batches = new AtomicInteger()

        @Query
        List<Item> twice() {
            return [new Item("1"), new Item("1")]
        }

        volatile Sinks.Many<Item> events

        @Subscription
        Publisher<Item> items() {
            events = Sinks.many().unicast().onBackpressureBuffer()
            return events.asFlux()
        }

        @Field
        @Batched
        List<String> value(@Source List<Item> items) {
            int batch = batches.incrementAndGet()
            return items.collect { it.id() + ":" + batch }
        }
    }
}
