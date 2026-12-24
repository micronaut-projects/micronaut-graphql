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
import graphql.GraphQL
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
import org.dataloader.BatchLoader
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.reactivestreams.Publisher
import reactor.core.Disposable
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.BlockingQueue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The batched fields in the modes of GraphQL Java that dispatch loads as they are made. A load
 * that GraphQL Java does not see is never dispatched, so every wait here has a timeout.
 */
class BatchedDispatchModeSpec extends Specification {

    static final String SPEC = "BatchedDispatchModeSpec"

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "a batched field is loaded with #mode"() {
        given:
        Api api = context.getBean(Api)
        int before = api.batches.get()

        when:
        ExecutionResult result = execute("{ books { tag } }", mode)

        then:
        result.errors.isEmpty()
        result.getData() == [books: [[tag: "tag 1"], [tag: "tag 2"]]]
        api.batches.get() == before + 1

        where:
        mode << Mode.values()
    }

    void "a batched field below a batched field is loaded with #mode"() {
        when:
        ExecutionResult result = execute("{ books { author { publisher } } }", mode)

        then:
        result.errors.isEmpty()
        result.getData() == [books: [[author: [publisher: "publisher of author 1"]], [author: [publisher: "publisher of author 2"]]]]

        where:
        mode << Mode.values()
    }

    void "a batched field next to the loads of a registrar loader is loaded with #mode"() {
        when:
        ExecutionResult result = execute("{ books { tag name chained author { publisher } } }", mode)

        then:
        result.errors.isEmpty()
        result.getData() == [books: [
                [tag: "tag 1", name: "name 1", chained: "name name 1", author: [publisher: "publisher of author 1"]],
                [tag: "tag 2", name: "name 2", chained: "name name 2", author: [publisher: "publisher of author 2"]]
        ]]

        where:
        mode << Mode.values()
    }

    void "each event of a subscription loads its batched fields with #mode"() {
        given:
        Api api = context.getBean(Api)
        ExecutionResult result = execute("subscription { events { revision chained } }", mode)
        BlockingQueue<ExecutionResult> received = new LinkedBlockingQueue<>()
        Disposable subscription = Flux.from((Publisher<ExecutionResult>) result.getData()).subscribe { received.add(it) }

        when:
        List<Map<String, Object>> values = (1..2).collect {
            // an equal object in each event, sent once the previous event is complete
            api.events.tryEmitNext(new Book("1")).orThrow()
            ExecutionResult event = received.poll(30, TimeUnit.SECONDS)
            assert event != null && event.errors.isEmpty()
            event.<Map<String, Map<String, Object>>> getData().events
        }

        then:
        values*.chained == ["name name 1", "name name 1"]
        values*.revision.toSet().size() == 2

        cleanup:
        subscription?.dispose()

        where:
        mode << Mode.values()
    }

    private ExecutionResult execute(String query, Mode mode) {
        GraphQLRequest request = GraphQLRequest.builder(query).build()
        request.configureExecutionInput { input ->
            def config = GraphQL.unusualConfiguration(input).dataloaderConfig()
            if (mode == Mode.CHAINING) {
                config.enableDataLoaderChaining(true)
            } else {
                config.enableDataLoaderExhaustedDispatching(true)
            }
        }
        return context.getBean(GraphQLExecutor).execute(request).toCompletableFuture().get(30, TimeUnit.SECONDS)
    }

    static enum Mode {
        CHAINING, EXHAUSTED_DISPATCHING
    }

    @Introspected
    static record Book(String id) {
    }

    @Introspected
    static record Author(String id) {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query { books: [Book] }
                type Subscription { events: Book }
                type Book { tag: String, name: String, chained: String, revision: String, author: Author }
                type Author { publisher: String }
            """))
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Registrar implements DataLoaderRegistrar {
        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            BatchLoader<String, String> names = { List<String> keys ->
                CompletableFuture.supplyAsync { keys.collect { "name " + it } }
            }
            registry.register("names", DataLoaderFactory.newDataLoader(names))
        }

        @Override
        Set<String> getDataLoaderNames() {
            return ["names"] as Set
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {

        final AtomicInteger batches = new AtomicInteger()
        final AtomicInteger revisions = new AtomicInteger()

        @Query
        List<Book> books() {
            return [new Book("1"), new Book("2")]
        }

        volatile Sinks.Many<Book> events

        @Subscription
        Publisher<Book> events() {
            events = Sinks.many().unicast().onBackpressureBuffer()
            return events.asFlux()
        }

        @Field
        @Batched
        List<String> tag(@Source List<Book> books) {
            batches.incrementAndGet()
            return books.collect { "tag " + it.id() }
        }

        @Field
        @Batched
        List<String> revision(@Source List<Book> books) {
            int revision = revisions.incrementAndGet()
            return books.collect { "revision " + revision }
        }

        @Field
        @Batched
        List<Author> author(@Source List<Book> books) {
            return books.collect { new Author("author " + it.id()) }
        }

        @Field
        @Batched
        List<String> publisher(@Source List<Author> authors) {
            return authors.collect { "publisher of " + it.id() }
        }

        @Field
        CompletionStage<String> name(@Source Book book, DataLoader<String, String> names) {
            return names.load(book.id())
        }

        @Field
        CompletionStage<String> chained(@Source Book book, DataLoader<String, String> names) {
            return names.load(book.id()).thenCompose { names.load(it) }
        }
    }
}
