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

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.ExperimentalApi
import graphql.GraphQL
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.incremental.IncrementalExecutionResult
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.inject.qualifiers.Qualifiers
import jakarta.inject.Named
import org.reactivestreams.FlowAdapters
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import io.micronaut.context.env.PropertySource
import io.micronaut.context.annotation.Requires
import io.micronaut.context.env.DevelopmentMode
import io.micronaut.core.annotation.NonBlocking
import io.micronaut.core.annotation.NonNull
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.GraphQLError
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.binding.RuntimeWiringConfigurer
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer
import io.micronaut.scheduling.annotation.ExecuteOn
import jakarta.inject.Singleton
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * Checks {@code graphql.execution.field-timeout} and {@code graphql.execution.field-timeouts}.
 */
class FieldTimeoutSpec extends Specification {

    static final String SPEC = "FieldTimeoutSpec"
    static volatile CountDownLatch interrupted
    static volatile CountDownLatch started
    static volatile CompletableFuture<String> pending
    static volatile CompletableFuture<List<String>> batch
    static volatile CountDownLatch cancelled
    static volatile CompletableFuture<Publisher<String>> events
    static volatile CountDownLatch release
    static volatile CountDownLatch ended
    static volatile CompletableFuture<Item> gate
    static volatile Object source

    @AutoCleanup
    ApplicationContext context

    def setup() {
        interrupted = new CountDownLatch(1)
        started = new CountDownLatch(1)
        pending = new CompletableFuture<>()
        batch = new CompletableFuture<>()
        cancelled = new CountDownLatch(1)
        events = new CompletableFuture<>()
        release = new CountDownLatch(1)
        ended = new CountDownLatch(1)
        gate = new CompletableFuture<>()
    }

    def cleanup() {
        pending.complete("released")
        batch.complete(["released"])
        release.countDown()
    }

    private void run(Map<String, Object> configuration) {
        context = ApplicationContext.run(["spec.name": SPEC] + configuration)
    }

    private CompletionStage<ExecutionResult> start(String query) {
        context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).build())
    }

    private ExecutionResult execute(String query) {
        start(query).toCompletableFuture().get(20, TimeUnit.SECONDS)
    }

    private static List<List<Object>> errors(ExecutionResult result) {
        result.errors.collect { [it.path.join("."), it.errorType as String, it.message] }
    }

    private static String timedOut(String coordinate) {
        "The field $coordinate did not complete within PT0.2S"
    }

    void "a blocking resolver is interrupted and the other fields still answer"() {
        given:
        run("graphql.execution.field-timeouts.Query.blocking": "200ms")

        when:
        def result = execute('{ blocking ok }')

        then:
        result.data == [blocking: null, ok: "ok"]
        errors(result) == [["blocking", "TIMEOUT", timedOut("Query.blocking")]]
        interrupted.await(10, TimeUnit.SECONDS)
    }

    void "an asynchronous resolver gives partial data, and its value is left alone"() {
        given:
        run("graphql.execution.field-timeouts.Query.async": "200ms")

        when:
        def result = execute('{ async ok }')

        then:
        result.data == [async: null, ok: "ok"]
        errors(result) == [["async", "TIMEOUT", timedOut("Query.async")]]
        !pending.done
    }

    void "a stage that gives no future is timed too, and gives its value or its error in time: #description"() {
        given:
        run("graphql.execution.field-timeouts.Query.staged": "200ms")

        when:
        def answer = start('{ staged ok }')
        end.call()
        def result = answer.toCompletableFuture().get(20, TimeUnit.SECONDS)

        then:
        result.data == [staged: value, ok: "ok"]
        errors(result)*.get(1) == types

        where:
        description | end                                                           | value   | types
        "late"      | { }                                                           | null    | ["TIMEOUT"]
        "a value"   | { pending.complete("value") }                                 | "value" | []
        "an error"  | { pending.completeExceptionally(new IllegalStateException()) } | null    | ["INTERNAL_ERROR"]
    }

    void "a batched resolver times out each field, and the batch is not cancelled"() {
        given:
        run("graphql.execution.field-timeouts.Item.batched": "200ms")

        when:
        def result = execute('{ items { name batched } }')

        then:
        result.data == [items: [[name: "item", batched: null], [name: "item", batched: null]]]
        errors(result)*.get(0).sort() == ["items.0.batched", "items.1.batched"]
        errors(result)*.get(1).unique() == ["TIMEOUT"]
        !batch.done
    }

    void "a value of a data loader that another field shares is not cancelled"() {
        given:
        run("graphql.execution.field-timeouts.Query.loaded": "200ms")

        when:
        def answer = start('{ loaded alsoLoaded }')
        Thread.sleep(600)
        batch.complete(["value"])
        def result = answer.toCompletableFuture().get(20, TimeUnit.SECONDS)

        then:
        result.data == [loaded: null, alsoLoaded: "value"]
        errors(result) == [["loaded", "TIMEOUT", timedOut("Query.loaded")]]
    }

    void "a non-null field that times out nulls its parent"() {
        given:
        run("graphql.execution.field-timeouts.Query.required": "200ms")

        when:
        def result = execute('{ required ok }')

        then:
        result.data == null
        errors(result) == [["required", "TIMEOUT", timedOut("Query.required")]]
    }

    void "the default applies to every pending field, but not to a property or to the calling thread"() {
        given:
        run("graphql.execution.field-timeout": "200ms")

        when:
        def result = execute('{ blocking async ok onCallingThread items { name } }')

        then:
        result.data == [blocking: null, async: null, ok: "ok", onCallingThread: "late", items: [[name: "item"], [name: "item"]]]
        errors(result)*.get(0).sort() == ["async", "blocking"]
    }

    void "a field that is named takes its own timeout instead of the default"() {
        given:
        run("graphql.execution.field-timeout": "200ms", "graphql.execution.field-timeouts.Query.async": "1h")

        when:
        def answer = start('{ async }')
        Thread.sleep(600)
        pending.complete("value")

        then:
        answer.toCompletableFuture().get(20, TimeUnit.SECONDS).data == [async: "value"]
    }

    void "a field whose own timeout is zero is exempt from the default"() {
        given:
        run("graphql.execution.field-timeout": "200ms", "graphql.execution.field-timeouts.Query.async": "0s")

        when:
        def answer = start('{ async }')
        Thread.sleep(600)
        pending.complete("value")

        then:
        answer.toCompletableFuture().get(20, TimeUnit.SECONDS).data == [async: "value"]
    }

    void "the default does not time a root field of a mutation, so that the next one waits for it"() {
        given:
        run("graphql.execution.field-timeout": "200ms")

        when:
        def answer = start('mutation { charge ship }')

        then:
        started.await(10, TimeUnit.SECONDS)
        !cancelled.await(600, TimeUnit.MILLISECONDS)

        when:
        pending.complete("charged")

        then:
        answer.toCompletableFuture().get(20, TimeUnit.SECONDS).data == [charge: "charged", ship: "shipped"]
        cancelled.count == 0
    }

    void "a root field of a mutation that is named times out, and the default applies below the root"() {
        given:
        run("graphql.execution.field-timeout": "200ms", "graphql.execution.field-timeouts.Mutation.charge": "200ms")

        when:
        def result = execute('mutation { charge item { echo } }')

        then:
        result.data == [charge: null, item: [echo: null]]
        errors(result)*.get(0).sort() == ["charge", "item.echo"]
    }

    void "the timeout of an interface field does not apply to a root field of a mutation"() {
        given:
        run("graphql.execution.field-timeouts.Chargeable.charge": "200ms")

        expect: "it applies to the field of another type that implements the interface"
        errors(execute('{ items { charge } }')).toSet() ==
                [["items.0.charge", "TIMEOUT", timedOut("Item.charge")], ["items.1.charge", "TIMEOUT", timedOut("Item.charge")]] as Set

        when:
        def answer = start('mutation { charge ship }')

        then: "the next field waits for the one before"
        started.await(10, TimeUnit.SECONDS)
        !cancelled.await(600, TimeUnit.MILLISECONDS)

        when:
        pending.complete("charged")

        then:
        answer.toCompletableFuture().get(20, TimeUnit.SECONDS).data == [charge: "charged", ship: "shipped"]
    }

    void "a deferred field that times out is null with its error, and a non-null one fails its fragment"() {
        given:
        run("graphql.execution.field-timeout": "200ms", "graphql.execution.incremental.enabled": true)
        def input = ExecutionInput.newExecutionInput("{ items { name ... @defer { $field } } }")
                .graphQLContext([(ExperimentalApi.ENABLE_INCREMENTAL_SUPPORT): true])
                .dataLoaderRegistry(new DataLoaderRegistry()).build()

        when:
        def result = context.getBean(GraphQL).execute(input) as IncrementalExecutionResult
        def payloads = Flux.from(result.incrementalItemPublisher).collectList().block(Duration.ofSeconds(20))*.incremental.flatten()

        then:
        payloads*.data == [data, data]
        payloads.every { it.errors.size() == 1 && it.errors[0].message.contains(message) }

        where:
        field     || data            | message
        "batched" || [batched: null] | "The field Item.batched did not complete within PT0.2S"
        "must"    || null            | "was declared as a non null type"
    }

    void "a coordinate of an interface applies to the types that implement it"() {
        given:
        run("graphql.execution.field-timeouts.Named.batched": "200ms")

        expect:
        errors(execute('{ items { batched } }'))*.get(1) == ["TIMEOUT", "TIMEOUT"]
    }

    void "a coordinate of a type takes precedence over that of its interface"() {
        given:
        run("graphql.execution.field-timeouts.Named.batched": "200ms",
                "graphql.execution.field-timeouts.Item.batched": "1h")

        when:
        def answer = start('{ items { batched } }')
        Thread.sleep(600)
        batch.complete(["a", "b"])

        then:
        answer.toCompletableFuture().get(20, TimeUnit.SECONDS).data == [items: [[batched: "a"], [batched: "b"]]]
    }

    void "the GraphQL bean has field timeouts when the application calls it itself"() {
        given:
        run("graphql.execution.field-timeout": "200ms")

        when:
        def result = context.getBean(GraphQL).execute('{ async ok }')

        then: "the error is reported by GraphQL Java's own handler"
        result.data == [async: null, ok: "ok"]
        result.errors*.path == [["async"]]
        result.errors[0].message.endsWith(timedOut("Query.async"))
    }

    void "a pending field is answered as unavailable when the application shuts down"() {
        given:
        run("graphql.execution.field-timeout": "1h")
        def answer = start('{ blocking async }').toCompletableFuture()
        assert started.await(10, TimeUnit.SECONDS)

        when:
        context.close()
        def result = answer.get(20, TimeUnit.SECONDS)

        then:
        errors(result).sort { it[0] } == [
                ["async", "UNAVAILABLE", "The field Query.async was stopped because the application is shutting down"],
                ["blocking", "UNAVAILABLE", "The field Query.blocking was stopped because the application is shutting down"]]
        interrupted.await(10, TimeUnit.SECONDS)
    }

    void "no field timeout adds no instrumentation"() {
        given:
        run([:])

        expect:
        !context.getBean(GraphQL).instrumentation.toString().contains("FieldTimeout")
        !context.getBean(GraphQL).instrumentation.instrumentations.any { it instanceof FieldTimeoutInstrumentation }
    }

    void "the application does not start with #coordinate"() {
        when:
        run(("graphql.execution.field-timeouts." + coordinate): "1s")

        then:
        def e = thrown(Exception)
        e.message.contains(message)

        where:
        coordinate             || message
        "Query.nope"           || "names Query.nope, which is no field of the schema"
        "query.ok"             || "names query.ok, which is no field of the schema"
        "Nope.ok"              || "names Nope.ok, which is no field of the schema"
        "Query"                || "names Query, which is no field of the schema"
        "Subscription.changes" || "the root field of a subscription has no timeout"
    }

    void "the application does not start when two interfaces disagree"() {
        when:
        run("graphql.execution.field-timeouts.Named.batched": "1s", "graphql.execution.field-timeouts.Other.batched": "2s")

        then:
        def e = thrown(Exception)
        e.message.contains("name Item.batched to choose one")
    }

    void "two interfaces of the subscription type may disagree, as its fields have no timeout"() {
        given:
        run("spec.subscription-interfaces": true,
                "graphql.execution.field-timeouts.Slow.latest": "200ms", "graphql.execution.field-timeouts.Slower.latest": "1h",
                "graphql.execution.field-timeouts.News.latest": "200ms")
        def arriving = new CompletableFuture<Publisher<String>>()
        source = arriving

        when: "an object type has the interfaces too, and chooses"
        def result = execute("{ news { latest } }")

        then:
        result.data == [news: [latest: null]]
        errors(result) == [["news.latest", "TIMEOUT", timedOut("News.latest")]]

        when:
        def answer = start("subscription { latest }").toCompletableFuture()
        Thread.sleep(600)

        then:
        !answer.done

        when:
        arriving.complete(Flux.just("first"))

        then:
        events(answer.get(20, TimeUnit.SECONDS))*.data == [[latest: "first"]]
    }

    void "a type other than the subscription type still has to choose between two interfaces that both have"() {
        when:
        run("spec.subscription-interfaces": true,
                "graphql.execution.field-timeouts.Slow.latest": "200ms", "graphql.execution.field-timeouts.Slower.latest": "1h")

        then:
        def e = thrown(Exception)
        e.message.contains("name News.latest to choose one")
    }

    void "a timeout of #value for #property is refused"() {
        when:
        run((property): value)
        context.getBean(GraphQLExecutionConfiguration)

        then:
        def e = thrown(Exception)
        e.message.contains(property)

        where:
        property                                    | value
        "graphql.execution.field-timeout"           | "0s"
        "graphql.execution.field-timeout"           | "soon"
        "graphql.execution.field-timeouts.Query.ok" | "-1s"
        "graphql.execution.field-timeouts.Query.ok" | "soon"
        "graphql.execution.field-timeouts.Query.ok" | 0
    }

    void "the application starts with #value for #property"() {
        when:
        run((property): value)
        def configuration = context.getBean(GraphQLExecutionConfiguration)

        then:
        configuration.fieldTimeout == null
        configuration.fieldTimeouts == timeouts

        where: "an empty value, such as that of a placeholder, stands for none"
        property                                       | value    || timeouts
        "graphql.execution.field-timeout"              | ""       || [:]
        "graphql.execution.field-timeout"              | '${X:}'  || [:]
        "graphql.execution.field-timeouts.Query.async" | ""       || [:]
        "graphql.execution.field-timeouts.Query.async" | '${X:}'  || [:]
        "graphql.execution.field-timeouts.Query.async" | "0s"     || ["Query.async": Duration.ZERO]
    }

    void "an environment variable sets the default"() {
        when:
        context = ApplicationContext.builder().propertySources(
                PropertySource.of("env", [GRAPHQL_EXECUTION_FIELD_TIMEOUT: "200ms"],
                        PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE),
                PropertySource.of("spec", ["spec.name": SPEC])).start()

        then:
        context.getBean(GraphQLExecutionConfiguration).fieldTimeout.toMillis() == 200
    }

    void "an environment variable cannot name a field, and stops the start"() {
        when:
        context = ApplicationContext.builder().propertySources(
                PropertySource.of("env", [GRAPHQL_EXECUTION_FIELD_TIMEOUTS_QUERY_ASYNC: "1h"],
                        PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE),
                PropertySource.of("spec", ["spec.name": SPEC])).start()

        then:
        thrown(Exception)
    }

    void "the publisher that the library made a future of is cancelled: #field"() {
        given:
        run(("graphql.execution.field-timeouts.Query." + field): "200ms")

        when:
        def result = execute("{ $field ok }")

        then:
        result.data == [(field): null, ok: "ok"]
        errors(result) == [[field, "TIMEOUT", timedOut("Query." + field)]]
        cancelled.await(10, TimeUnit.SECONDS)

        where: "a resolver method, one on an executor, and a data fetcher of the application's own"
        field << ["mono", "offloadedMono", "raw", "rawFlow", "rawBoth"]
    }

    void "a future that a resolver on an executor gave is left alone, since another field shares it: #field"() {
        given:
        run(("graphql.execution.field-timeouts.Query." + field): "200ms", "spec.wrapping": true)
        def other = start("{ alsoCached }").toCompletableFuture()

        when:
        def result = execute("{ $field }")

        then: "the field's own part of the work ends"
        errors(result) == [[field, "TIMEOUT", timedOut("Query." + field)]]
        ended.await(10, TimeUnit.SECONDS)

        when: "whatever else ends with it has the time to"
        if (field == "cachedLate") {
            assert interrupted.await(10, TimeUnit.SECONDS)
        }
        Thread.sleep(300)

        then:
        !pending.done
        !other.done

        when:
        pending.complete("value")

        then:
        other.get(20, TimeUnit.SECONDS).data == [alsoCached: "value"]

        where: "the resolver gave it before the timeout, or once it was interrupted"
        field << ["cached", "cachedLate"]
    }

    void "a field that is fetched while another is being fetched is not cancelled with it"() {
        given:
        run("graphql.execution.field-timeouts.Query.opensGate": "200ms")

        when: "opensGate completes the parent of echo, which is so fetched within its call"
        def answer = start("{ gated { echo } opensGate }").toCompletableFuture()

        then:
        !cancelled.await(600, TimeUnit.MILLISECONDS)

        when:
        pending.complete("value")
        def result = answer.get(20, TimeUnit.SECONDS)

        then:
        result.data == [gated: [echo: "value"], opensGate: null]
        errors(result) == [["opensGate", "TIMEOUT", timedOut("Query.opensGate")]]
    }

    void "a field is answered though what its cancellation calls blocks, when #reason"() {
        given:
        run("graphql.execution.field-timeouts.Query.stuck": timeout)
        def answer = start("{ stuck ok }").toCompletableFuture()

        when:
        if (closing) {
            assert started.await(10, TimeUnit.SECONDS)
            context.close()
        }
        def result = answer.get(20, TimeUnit.SECONDS)

        then:
        result.data == [stuck: null, ok: "ok"]
        errors(result)*.get(1) == [type]
        cancelled.await(10, TimeUnit.SECONDS)
        release.count == 1

        where:
        reason                      | timeout | closing || type
        "it times out"              | "200ms" | false   || "TIMEOUT"
        "the application shuts down" | "1h"   | true    || "UNAVAILABLE"
    }

    void "a resolver is interrupted though an instrumentation wraps its value"() {
        given:
        run("graphql.execution.field-timeouts.Query.blocking": "200ms", "spec.wrapping": true)

        when:
        def result = execute('{ blocking }')

        then:
        errors(result) == [["blocking", "TIMEOUT", timedOut("Query.blocking")]]
        interrupted.await(10, TimeUnit.SECONDS)
    }

    void "the root field of a subscription has no timeout"() {
        given:
        run("graphql.execution.field-timeout": "200ms", "spec.several": true)
        def graphQL = context.getBean(GraphQL, Qualifiers.byName("first"))

        when:
        def answer = graphQL.executeAsync(ExecutionInput.newExecutionInput("subscription { changes }"))
        Thread.sleep(600)
        events.complete(Flux.just("changed"))
        def result = answer.get(20, TimeUnit.SECONDS)

        then:
        result.errors.empty
        result.data instanceof Publisher
    }

    void "the events whose fields time out come before the failure of a source that is #kind"() {
        given:
        run("graphql.execution.field-timeout": "200ms")
        source = value

        when:
        def events = events(execute("subscription { ticks { name $field } }"))

        then:
        events.size() == 2
        events[0].data == [ticks: [name: "item", (field): null]]
        errors(events[0]) == [["ticks.$field", "TIMEOUT", timedOut("Item.$field")]]
        !events[1].dataPresent
        errors(events[1]) == [["ticks", "INTERNAL_ERROR", "Internal server error"]]
        field == "batched" || cancelled.await(10, TimeUnit.SECONDS)

        where:
        kind                      | field     | value
        "a Publisher"             | "echo"    | failingSource()
        "a Publisher"             | "batched" | failingSource()
        "a future"                | "echo"    | CompletableFuture.completedFuture(failingSource())
        "a Flow.Publisher"        | "echo"    | FlowAdapters.toFlowPublisher(failingSource())
        "both kinds of publisher" | "echo"    | new Both(failingSource())
    }

    void "a publisher that a data fetcher of the application's own gives for a field of an event is timed: #field"() {
        given:
        run("graphql.execution.field-timeout": "200ms")
        source = Flux.just(new Item())

        when:
        def events = events(execute("subscription { ticks { name $field } }"))

        then:
        events*.data == [[ticks: [name: "item", (field): null]]]
        errors(events[0]) == [["ticks.$field", "TIMEOUT", timedOut("Item.$field")]]
        cancelled.await(10, TimeUnit.SECONDS)

        where:
        field << ["raw", "rawFlow", "rawBoth"]
    }

    void "a source that arrives after the field timeout still gives its events and its failure"() {
        given:
        run("graphql.execution.field-timeout": "200ms", "graphql.execution.timeout": "1h")
        def arriving = new CompletableFuture<Object>()
        source = arriving

        when:
        def answer = start("subscription { ticks { name } }").toCompletableFuture()
        Thread.sleep(600)

        then:
        !answer.done

        when:
        arriving.complete(failingSource())
        def events = events(answer.get(20, TimeUnit.SECONDS))

        then:
        events*.dataPresent == [true, false]
        events[0].data == [ticks: [name: "item"]]
        errors(events[1])*.get(1) == ["INTERNAL_ERROR"]
    }

    void "the timeout of the operation ends the wait for a source, which has no field timeout"() {
        given:
        run("graphql.execution.field-timeout": "200ms", "graphql.execution.timeout": "1s")
        def arriving = new CompletableFuture<Object>()
        source = arriving

        when:
        def result = execute("subscription { ticks { name } }")

        then:
        !result.dataPresent
        result.errors*.errorType == [GraphQLErrorType.TIMEOUT]
        result.errors[0].path == null
        new PollingConditions(timeout: 10).eventually { assert arriving.cancelled }
    }

    void "what a field with a timeout started ends with the operation, when #reason"() {
        given:
        run(["graphql.execution.field-timeout": "1h"] + configuration)

        when:
        def answer = start("{ blocking mono }").toCompletableFuture()
        assert started.await(10, TimeUnit.SECONDS)
        if (cancelling) {
            answer.cancel(true)
        }

        then:
        interrupted.await(10, TimeUnit.SECONDS)
        cancelled.await(10, TimeUnit.SECONDS)
        cancelling || answer.get(20, TimeUnit.SECONDS).errors*.errorType == [GraphQLErrorType.TIMEOUT]

        where:
        reason            | configuration                       | cancelling
        "it times out"    | ["graphql.execution.timeout": "5s"] | false
        "it is cancelled" | [:]                                 | true
    }

    void "a timeout is reported, and its field cancelled, in the context of the request"() {
        given:
        run("graphql.execution.field-timeout": "200ms", "spec.handler": true)

        when:
        def result = PropagatedContext.empty().plus(new User("alice")).propagate({ start("{ contextual }") } as Supplier)
                .toCompletableFuture().get(20, TimeUnit.SECONDS)

        then:
        result.errors*.message == ["Query.contextual of alice"]
        pending.get(10, TimeUnit.SECONDS) == "alice"
    }

    private static List<ExecutionResult> events(ExecutionResult result) {
        Flux.from(result.<Publisher<ExecutionResult>> getData()).collectList().block(Duration.ofSeconds(20))
    }

    private static Flux<Object> failingSource() {
        Flux.<Object> just(new Item()).concatWith(Flux.error(new IllegalStateException("internal detail")))
    }

    /**
     * A publisher of Reactive Streams and of the JDK.
     */
    static class Both implements Publisher<Object>, Flow.Publisher<Object> {
        private final Publisher<Object> publisher

        Both(Publisher<Object> publisher) {
            this.publisher = publisher
        }

        @Override
        void subscribe(Subscriber<? super Object> subscriber) {
            publisher.subscribe(subscriber)
        }

        @Override
        void subscribe(Flow.Subscriber<? super Object> subscriber) {
            FlowAdapters.toFlowPublisher(publisher).subscribe(subscriber)
        }
    }

    static class User implements PropagatedContextElement {
        final String name

        User(String name) {
            this.name = name
        }

        static String current() {
            PropagatedContext.getOrEmpty().find(User).map { it.name }.orElse("nobody")
        }
    }

    @Singleton
    @Requires(property = "spec.handler", value = "true")
    static class Handler {
        @GraphQLError
        graphql.GraphQLError timedOut(GraphQLFieldTimeoutException exception) {
            graphql.GraphQLError.newError().message("$exception.coordinate of ${User.current()}").build()
        }
    }

    void "a field of one of several GraphQL beans can be named: #field"() {
        when:
        run(("graphql.execution.field-timeouts.Query." + field): "1s", "spec.several": true)

        then:
        context.getBeansOfType(GraphQL).size() == 2

        where: "a field that both beans have, or only the one, or only the other"
        field << ["ok", "onlyFirst", "onlySecond"]
    }

    void "a field that the schema does not have does not stop the start in development mode"() {
        when:
        run("graphql.execution.field-timeouts.Query.nope": "1s", (DevelopmentMode.PROPERTY): true)

        then:
        context.getBean(GraphQL).execute("{ ok }").errors.empty
    }

    void "a timeout that is no duration stops the start in development mode too"() {
        when:
        run("graphql.execution.field-timeouts.Query.ok": "soon", (DevelopmentMode.PROPERTY): true)

        then:
        def e = thrown(Exception)
        e.message.contains("is not a duration")
    }

    void "a field that none of several GraphQL beans has stops the start"() {
        when:
        run("graphql.execution.field-timeouts.Query.nope": "1s", "spec.several": true)

        then:
        def e = thrown(Exception)
        e.message.contains("names Query.nope, which is no field of the schema")
    }

    @Factory
    @Requires(property = "spec.several", value = "true")
    static class SeveralBeans {
        @Singleton
        @Named("first")
        GraphQL first() { graphQL("onlyFirst") }

        @Singleton
        @Named("second")
        GraphQL second() { graphQL("onlySecond") }

        private static GraphQL graphQL(String own) {
            def registry = new SchemaParser().parse("type Query { ok: String, $own: String } type Subscription { changes: String }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type("Subscription") { it.dataFetcher("changes", { environment -> FieldTimeoutSpec.events } as DataFetcher) }
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    @Singleton
    @Requires(property = "spec.wrapping", value = "true")
    static class Wrapping extends SimplePerformantInstrumentation {
        @Override
        DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters,
                                             InstrumentationState state) {
            return { environment ->
                def value = dataFetcher.get(environment)
                value instanceof CompletionStage
                        ? value.whenComplete { result, error -> FieldTimeoutSpec.ended.countDown() }
                        : value
            } as DataFetcher
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "FieldTimeoutSpec")
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse('''
                type Query { ok: String, blocking: String, async: String, mono: String, required: String!, onCallingThread: String,
                             loaded: String, alsoLoaded: String, items: [Item],
                             offloadedMono: String, raw: String, stuck: String, gated: Item, opensGate: String,
                             cached: String, cachedLate: String, alsoCached: String,
                             rawFlow: String, rawBoth: String, contextual: String, staged: String }
                interface Named { batched: String }
                interface Other { batched: String }
                interface Chargeable { charge: String }
                type Item implements Named & Other & Chargeable { name: String, charge: String, batched: String, echo: String, must: String!,
                             raw: String, rawFlow: String, rawBoth: String }
                type Mutation implements Chargeable { charge: String, ship: String, item: Item }
                type Subscription { changes: String, ticks: Item }
            '''))
        }
    }

    @Singleton
    @Requires(property = "spec.subscription-interfaces", value = "true")
    static class SubscriptionInterfaces implements TypeDefinitionRegistryConfigurer, RuntimeWiringConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse('''
                interface Slow { latest: String }
                interface Slower { latest: String }
                type News implements Slow & Slower { latest: String }
                extend type Query { news: News }
                extend type Subscription implements Slow & Slower { latest: String }
            '''))
        }

        @Override
        void configure(RuntimeWiring.Builder builder) {
            builder.type("Query") { it.dataFetcher("news", { environment -> [:] } as DataFetcher) }
            builder.type("News") { it.dataFetcher("latest", { environment -> FieldTimeoutSpec.pending } as DataFetcher) }
            builder.type("Subscription") { it.dataFetcher("latest", { environment -> FieldTimeoutSpec.source } as DataFetcher) }
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "FieldTimeoutSpec")
    static class Loaders implements DataLoaderRegistrar {
        @Override
        void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            registry.register("values", DataLoaderFactory.newDataLoader({ List<String> keys -> FieldTimeoutSpec.batch }))
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "FieldTimeoutSpec")
    static class Wiring implements RuntimeWiringConfigurer {
        @Override
        void configure(RuntimeWiring.Builder builder) {
            ["Query", "Item"].each {
                builder.type(TypeRuntimeWiring.newTypeWiring(it)
                        .dataFetcher("raw", { environment -> untilCancelled() } as DataFetcher)
                        .dataFetcher("rawFlow", { environment -> FlowAdapters.toFlowPublisher(untilCancelled()) } as DataFetcher)
                        .dataFetcher("rawBoth", { environment -> new Both(untilCancelled()) } as DataFetcher))
            }
            builder.type(TypeRuntimeWiring.newTypeWiring("Query")
                    .dataFetcher("staged", { environment -> withoutFuture(FieldTimeoutSpec.pending) } as DataFetcher))
            builder.type(TypeRuntimeWiring.newTypeWiring("Subscription").dataFetcher("ticks", { environment -> FieldTimeoutSpec.source } as DataFetcher))
        }
    }

    /**
     * A stage whose optional operation to give a future is not supported.
     */
    private static CompletionStage<String> withoutFuture(CompletionStage<String> stage) {
        (CompletionStage<String>) Proxy.newProxyInstance(FieldTimeoutSpec.classLoader, [CompletionStage] as Class[], { proxy, method, arguments ->
            if (method.name == "toCompletableFuture") {
                throw new UnsupportedOperationException()
            }
            method.invoke(stage, arguments)
        } as InvocationHandler)
    }

    // a field is cancelled after it is answered, which may be during the next test: its own latch is counted down
    private static Mono<String> untilCancelled() {
        CountDownLatch latch = cancelled
        Mono.<String> never().doOnCancel { latch.countDown() }
    }

    static class Item {
        String getName() { "item" }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = "FieldTimeoutSpec")
    static class Api {
        // on the calling thread, so that a slow start of the executor cannot time it out
        @Query
        @NonBlocking
        String ok() { "ok" }

        @Query
        String blocking() {
            FieldTimeoutSpec.started.countDown()
            block()
        }

        @Query
        String required() { block() }

        private static String block() {
            CountDownLatch latch = FieldTimeoutSpec.interrupted
            try {
                Thread.sleep(30_000)
            } catch (InterruptedException ignored) {
                latch.countDown()
            }
            "late"
        }

        @Query
        CompletionStage<String> async() { FieldTimeoutSpec.pending }

        @Query
        @NonBlocking
        String onCallingThread() {
            Thread.sleep(600)
            "late"
        }

        @Query
        CompletionStage<String> loaded(DataLoader<String, String> values) { values.load("key") }

        @Query
        CompletionStage<String> alsoLoaded(DataLoader<String, String> values) { values.load("key") }

        @Query
        Mono<String> mono() { untilCancelled() }

        @Query
        @ExecuteOn("io")
        Mono<String> offloadedMono() { untilCancelled() }

        @Query
        Mono<String> stuck() {
            FieldTimeoutSpec.started.countDown()
            CountDownLatch latch = FieldTimeoutSpec.cancelled
            CountDownLatch blocked = FieldTimeoutSpec.release
            Mono.<String> never().doOnCancel {
                latch.countDown()
                blocked.await()
            }
        }

        @Query
        @ExecuteOn("io")
        CompletionStage<String> cached() { FieldTimeoutSpec.pending }

        @Query
        @ExecuteOn("io")
        CompletionStage<String> cachedLate() {
            block()
            FieldTimeoutSpec.pending
        }

        @Query
        @ExecuteOn("io")
        CompletionStage<String> alsoCached() { FieldTimeoutSpec.pending }

        @Query
        Mono<String> contextual() {
            Mono.<String> never().doOnCancel { FieldTimeoutSpec.pending.complete(User.current()) }
        }

        @Query
        CompletionStage<Item> gated() { FieldTimeoutSpec.gate }

        @Query
        CompletionStage<String> opensGate() {
            FieldTimeoutSpec.gate.complete(new Item())
            new CompletableFuture<String>()
        }

        @Mutation
        CompletionStage<String> charge() {
            FieldTimeoutSpec.started.countDown()
            FieldTimeoutSpec.pending
        }

        @Mutation
        @NonBlocking
        String ship() {
            FieldTimeoutSpec.cancelled.countDown()
            "shipped"
        }

        @Mutation
        @NonBlocking
        Item item() { new Item() }

        @Field
        CompletionStage<String> charge(@Source Item item) { FieldTimeoutSpec.pending }

        @Field
        @NonNull
        CompletionStage<String> must(@Source Item item) { FieldTimeoutSpec.pending }

        @Field
        Mono<String> echo(@Source Item item) {
            CountDownLatch latch = FieldTimeoutSpec.cancelled
            Mono.fromFuture(FieldTimeoutSpec.pending, true).doOnCancel { latch.countDown() }
        }

        @Query
        @NonBlocking
        List<Item> items() { [new Item(), new Item()] }

        @Field
        @Batched
        CompletionStage<List<String>> batched(@Source List<Item> items) { FieldTimeoutSpec.batch }
    }
}
