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
import io.micronaut.core.annotation.NonBlocking
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Argument
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.annotation.Subscription
import io.micronaut.http.HttpRequest
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

class BatchedDataFetcherSpec extends Specification {

    static final String SPEC = "BatchedDataFetcherSpec"
    static final String UNSUPPORTED = "BatchedDataFetcherSpec.unsupported"

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "each object gets its value of a batch that is a #field"() {
        when:
        ExecutionResult result = execute("{ items { value: $field } }")

        then:
        result.errors.isEmpty()
        result.getData() == [items: expected.collect { [value: it] }]

        where:
        field                | expected
        "list"               | ["list 1", "list 2", "list 3"]
        "nonBlockingList"    | ["nonBlockingList 1", "nonBlockingList 2", "nonBlockingList 3"]
        "publisher"          | ["publisher 1", "publisher 2", "publisher 3"]
        "monoOfList"         | ["monoOfList 1", "monoOfList 2", "monoOfList 3"]
        "stageOfList"        | ["stageOfList 1", "stageOfList 2", "stageOfList 3"]
        // a map gives no value for an object that is not one of its keys
        "partialMap"         | ["partialMap 1", null, "partialMap 3"]
        "nonBlockingMap"     | ["nonBlockingMap 1", null, "nonBlockingMap 3"]
        "monoOfMap"          | ["monoOfMap 1", null, "monoOfMap 3"]
        "stageOfMap"         | ["stageOfMap 1", null, "stageOfMap 3"]
        // no result, or an empty one, gives none of the objects a value
        "nullList"           | [null, null, null]
        "nonBlockingNull"    | [null, null, null]
        "emptyList"          | [null, null, null]
        "nullMap"            | [null, null, null]
        "nonBlockingNullMap" | [null, null, null]
        "stageOfNullList"    | [null, null, null]
        "stageOfNullMap"     | [null, null, null]
        "emptyMono"          | [null, null, null]
        "emptyFlux"          | [null, null, null]
    }

    void "a batch with a number of values that is not that of its objects fails each of its fields: #field"() {
        when:
        ExecutionResult result = execute("{ items { id value: $field } }")

        then:
        result.errors*.path as Set == [["items", 0, "value"], ["items", 1, "value"], ["items", 2, "value"]] as Set
        result.errors.size() == 3
        result.getData() == [items: [[id: "1", value: null], [id: "2", value: null], [id: "3", value: null]]]

        where:
        field << ["tooFew", "tooMany"]
    }

    void "a batch that fails for an event of a subscription fails its field of that event"() {
        when:
        ExecutionResult result = execute("subscription { changes { id value: failed } }")
        List<ExecutionResult> events = Flux.from((Publisher<ExecutionResult>) result.getData()).collectList().block()

        then: "in any order, as the batch of each event is loaded on its own"
        events*.getData() as Set == [[changes: [id: "1", value: null]], [changes: [id: "2", value: null]]] as Set
        events*.errors*.path == [[["changes", "value"]], [["changes", "value"]]]
    }

    void "a #kind batch method that throws an Error fails its fields"() {
        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ items { id value: $field } }").build())
                .toCompletableFuture().get(2, TimeUnit.SECONDS)

        then:
        result.getData() == [items: [[id: "1", value: null], [id: "2", value: null], [id: "3", value: null]]]
        result.errors*.path == [["items", 0, "value"], ["items", 1, "value"], ["items", 2, "value"]]
        result.errors*.message == ["Internal server error"] * 3

        where:
        kind           | field
        "blocking"     | "error"
        "non-blocking" | "nonBlockingError"
    }

    void "an object of an event of a subscription that cannot be removed from the cache fails its field of that event"() {
        when:
        ExecutionResult result = execute("subscription { fragile { value: fragileValue } }")
        List<ExecutionResult> events = Flux.from((Publisher<ExecutionResult>) result.getData()).collectList().block(Duration.ofSeconds(2))

        then:
        events*.getData() == [[fragile: [value: null]], [fragile: [value: null]]]
        events*.errors*.path == [[["fragile", "value"]], [["fragile", "value"]]]
    }

    void "a batch method takes its objects as a set, without the duplicates"() {
        when:
        ExecutionResult result = execute("{ duplicates { value: $field } }")

        then:
        result.errors.isEmpty()
        result.getData() == [duplicates: [[value: "LinkedHashSet [2, 1]"], [value: "LinkedHashSet [2, 1]"], [value: "LinkedHashSet [2, 1]"]]]

        where:
        field << ["set", "setToMap"]
    }

    void "a batch method takes the request that the operation is executed for"() {
        when:
        ExecutionResult result = execute("{ items { request locale path } }") {
            it.locale(Locale.FRENCH).httpRequest(HttpRequest.GET("/graphql"))
        }

        then:
        result.errors.isEmpty()
        result.getData().items.every { it == [request: "{ items { request locale path } }", locale: "fr", path: "/graphql"] }
    }

    void "a batch is split at the maximum size of the method"() {
        given:
        Api api = context.getBean(Api)
        api.batches.clear()

        when:
        ExecutionResult result = execute("{ items { limited } }")

        then:
        result.errors.isEmpty()
        result.getData() == [items: [[limited: "1"], [limited: "2"], [limited: "3"]]]

        and: "in any order, as the batches run at the same time"
        api.batches.toSorted { it.first() } == [["1", "2"], ["3"]]
    }

    void "a batch method with a parameter that is not of the batch fails at startup: #parameter"(String parameter, String message) {
        when:
        ApplicationContext.run(["spec.name": UNSUPPORTED, "spec.parameter": parameter]).withCloseable { it.getBean(GraphQL) }

        then:
        def e = thrown(RuntimeException)
        rootCause(e) instanceof IllegalStateException
        rootCause(e).message == message

        where: "an explicit @Argument is an argument also if its type is one of the batch"
        parameter  | message
        "limit"    | "A @Batched method can take only its @Source list, a GraphQLRequest, a Locale, an HttpRequest," +
                " an Authentication or other Principal, or a BatchLoaderEnvironment, not the parameter limit"
        "language" | "A @Batched method takes no field arguments, so its parameter language cannot have @Argument"
    }

    private ExecutionResult execute(String query, @DelegatesTo(GraphQLRequest.Builder) Closure<?> customizer = { it }) {
        GraphQLRequest.Builder builder = GraphQLRequest.builder(query)
        customizer.call(builder)
        return context.getBean(GraphQLExecutor).execute(builder.build()).toCompletableFuture().join()
    }

    private static Throwable rootCause(Throwable e) {
        return e.cause == null ? e : rootCause(e.cause)
    }

    @Introspected
    static record Item(String id) {
    }

    /**
     * An object whose hash code can be had only until its value is loaded, such as an entity that
     * is detached from its session meanwhile.
     */
    @Introspected
    static class Fragile {
        volatile boolean detached

        @Override
        int hashCode() {
            if (detached) {
                throw new IllegalStateException("detached")
            }
            return 1
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query { items: [Item!]!, duplicates: [Item!]! }
                type Subscription { changes: Item, fragile: Fragile }
                type Fragile { fragileValue: String }
                type Item {
                    id: ID!
                    list: String, publisher: String, monoOfList: String, stageOfList: String
                    partialMap: String, monoOfMap: String, stageOfMap: String
                    nullList: String, emptyList: String, nullMap: String, stageOfNullList: String, stageOfNullMap: String
                    emptyMono: String, emptyFlux: String
                    nonBlockingList: String, nonBlockingMap: String, nonBlockingNull: String, nonBlockingNullMap: String
                    tooFew: String, tooMany: String, failed: String
                    set: String, setToMap: String
                    request: String, locale: String, path: String
                    limited: String
                    error: String, nonBlockingError: String
                }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {

        final List<List<String>> batches = new CopyOnWriteArrayList<>()

        @Query
        List<Item> items() {
            return [new Item("1"), new Item("2"), new Item("3")]
        }

        @Query
        List<Item> duplicates() {
            return [new Item("2"), new Item("1"), new Item("2")]
        }

        @Subscription
        Publisher<Item> changes() {
            return Flux.just(new Item("1"), new Item("2"))
        }

        @Subscription
        Publisher<Fragile> fragile() {
            return Flux.just(new Fragile(), new Fragile())
        }

        @Field
        @Batched
        List<String> fragileValue(@Source List<Fragile> fragile) {
            fragile.each { it.detached = true }
            return fragile.collect { "value" }
        }

        @Field
        @Batched
        List<String> error(@Source List<Item> items) {
            throw new NoClassDefFoundError("example/Missing")
        }

        @Field
        @Batched
        @NonBlocking
        List<String> nonBlockingError(@Source List<Item> items) {
            throw new NoClassDefFoundError("example/Missing")
        }

        @Field
        @Batched
        List<String> list(@Source List<Item> items) {
            return values("list", items)
        }

        @Field
        @Batched
        @NonBlocking
        List<String> nonBlockingList(@Source List<Item> items) {
            return values("nonBlockingList", items)
        }

        @Field
        @Batched
        Publisher<String> publisher(@Source List<Item> items) {
            return Flux.fromIterable(values("publisher", items))
        }

        @Field
        @Batched
        Mono<List<String>> monoOfList(@Source List<Item> items) {
            return Mono.just(values("monoOfList", items))
        }

        @Field
        @Batched
        CompletionStage<List<String>> stageOfList(@Source List<Item> items) {
            return CompletableFuture.completedFuture(values("stageOfList", items))
        }

        @Field
        @Batched
        Map<Item, String> partialMap(@Source List<Item> items) {
            return partial("partialMap", items)
        }

        @Field
        @Batched
        @NonBlocking
        Map<Item, String> nonBlockingMap(@Source List<Item> items) {
            return partial("nonBlockingMap", items)
        }

        @Field
        @Batched
        Mono<Map<Item, String>> monoOfMap(@Source List<Item> items) {
            return Mono.just(partial("monoOfMap", items))
        }

        @Field
        @Batched
        CompletionStage<Map<Item, String>> stageOfMap(@Source List<Item> items) {
            return CompletableFuture.completedFuture(partial("stageOfMap", items))
        }

        @Field
        @Batched
        @Nullable List<String> nullList(@Source List<Item> items) {
            return null
        }

        @Field
        @Batched
        @NonBlocking
        @Nullable List<String> nonBlockingNull(@Source List<Item> items) {
            return null
        }

        @Field
        @Batched
        List<String> emptyList(@Source List<Item> items) {
            return []
        }

        @Field
        @Batched
        @Nullable Map<Item, String> nullMap(@Source List<Item> items) {
            return null
        }

        @Field
        @Batched
        @NonBlocking
        @Nullable Map<Item, String> nonBlockingNullMap(@Source List<Item> items) {
            return null
        }

        @Field
        @Batched
        CompletionStage<@Nullable List<String>> stageOfNullList(@Source List<Item> items) {
            return CompletableFuture.completedFuture(null)
        }

        @Field
        @Batched
        CompletionStage<@Nullable Map<Item, String>> stageOfNullMap(@Source List<Item> items) {
            return CompletableFuture.completedFuture(null)
        }

        @Field
        @Batched
        Mono<List<String>> emptyMono(@Source List<Item> items) {
            return Mono.empty()
        }

        @Field
        @Batched
        Flux<String> emptyFlux(@Source List<Item> items) {
            return Flux.empty()
        }

        @Field
        @Batched
        List<String> tooFew(@Source List<Item> items) {
            return ["one"]
        }

        @Field
        @Batched
        Flux<String> tooMany(@Source List<Item> items) {
            return Flux.range(0, items.size() + 1).map { it.toString() }
        }

        @Field
        @Batched
        List<String> failed(@Source List<Item> items) {
            throw new IllegalStateException("failed")
        }

        @Field
        @Batched
        List<String> set(@Source Set<Item> items) {
            return items.collect { describe(items) }
        }

        @Field
        @Batched
        Map<Item, String> setToMap(@Source Set<Item> items) {
            return items.collectEntries { [(it): describe(items)] }
        }

        @Field
        @Batched
        List<String> request(@Source List<Item> items, GraphQLRequest request) {
            return items.collect { request.document }
        }

        @Field
        @Batched
        List<String> locale(@Source List<Item> items, @Nullable Locale locale) {
            return items.collect { locale.toString() }
        }

        @Field
        @Batched
        List<String> path(@Source List<Item> items, @Nullable HttpRequest<?> request) {
            return items.collect { request.path }
        }

        @Field
        @Batched(maxBatchSize = 2)
        List<String> limited(@Source List<Item> items) {
            batches << items*.id()
            return items*.id()
        }

        private static List<String> values(String name, Collection<Item> items) {
            return items.collect { name + " " + it.id() }
        }

        private static Map<Item, String> partial(String name, Collection<Item> items) {
            return items.findAll { it.id() != "2" }.collectEntries { [(it): name + " " + it.id()] }
        }

        private static String describe(Set<Item> items) {
            return items.class.simpleName + " " + items*.id()
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = UNSUPPORTED)
    static class UnsupportedSchema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("type Query { items: [Item!]! } type Item { id: ID!, limited(limit: Int): String }"))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = UNSUPPORTED)
    @Requires(property = "spec.parameter", value = "limit")
    static class UnsupportedApi {
        @Field
        @Batched
        List<String> limited(@Source List<Item> items, int limit) {
            return items*.id()
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = UNSUPPORTED)
    @Requires(property = "spec.parameter", value = "language")
    static class UnsupportedArgumentApi {
        @Field
        @Batched
        List<String> limited(@Source List<Item> items, @Argument Locale language) {
            return items*.id()
        }
    }
}
