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
package io.micronaut.graphql.tracing

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQLContext
import graphql.Scalars
import graphql.execution.DataFetcherResult
import graphql.execution.ExecutionStepInfo
import graphql.execution.ResultPath
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLObjectType
import groovy.transform.CompileStatic
import io.opentelemetry.api.OpenTelemetry
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.GraphQLRequestOutcome
import io.opentelemetry.api.baggage.Baggage
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.Span
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextConfiguration
import io.opentelemetry.context.Context
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import org.dataloader.BatchLoaderEnvironment
import org.dataloader.DataLoader
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.util.concurrent.CompletionException

class GraphQLTracingInstrumentationSpec extends Specification {

    InMemorySpanExporter spans = InMemorySpanExporter.create()

    GraphQLTracingInstrumentation instrumentation = new GraphQLTracingInstrumentation(openTelemetry(spans), new GraphQLTracingConfiguration())

    void "overlapping fetches of a field at the same path each run with their own span: #mode"() {
        given: "two events of a subscription, which fetch the same field at the same path"
        PropagatedContextConfiguration.set(mode)
        def state = instrumentation.createState(null)
        instrumentation.beginExecution(executionParameters(), state)
        def first = parameters()
        def second = parameters()
        def current = { Span.current().spanContext.spanId } as DataFetcher<String>

        when: "the second fetch begins before the first one's data fetcher runs"
        def firstContext = instrumentation.beginFieldFetching(first, state)
        def secondContext = instrumentation.beginFieldFetching(second, state)
        def firstFetcher = instrumentation.instrumentDataFetcher(current, first, state)
        def secondFetcher = instrumentation.instrumentDataFetcher(current, second, state)
        String secondSpan = secondFetcher.get(second.environment)
        String firstSpan = firstFetcher.get(first.environment)
        firstContext.onCompleted("value", null)

        then: "each fetcher ran with its own span, which ends when its fetch completes"
        firstSpan != secondSpan
        spans.finishedSpanItems*.spanId == [firstSpan]

        when:
        secondContext.onCompleted("value", null)

        then:
        spans.finishedSpanItems*.spanId == [firstSpan, secondSpan]

        cleanup:
        PropagatedContextConfiguration.reset()

        where:
        mode << PropagatedContextConfiguration.Mode.values()
    }

    void "data-fetchers=false still propagates operation span and baggage without creating field spans"() {
        given:
        def config = new GraphQLTracingConfiguration(dataFetchers: false)
        def opOnly = new GraphQLTracingInstrumentation(openTelemetry(spans), config)
        def state = opOnly.createState(null)
        String observedSpan = null
        String observedBaggage = null
        def fetcher = { env ->
            observedSpan = Span.current().spanContext.spanId
            observedBaggage = Baggage.current().getEntryValue("tenant")
            "ok"
        } as DataFetcher<String>

        when:
        def scope = Baggage.builder().put("tenant", "acme").build().storeInContext(Context.current()).makeCurrent()
        def observation
        try {
            observation = opOnly.observe(GraphQLRequest.builder("{ ticks }").build())
        } finally {
            scope.close()
        }
        def execContext = opOnly.beginExecution(executionParameters(observation), state)
        def params = parameters()
        assert opOnly.beginFieldFetching(params, state) == null
        def instrumented = opOnly.instrumentDataFetcher(fetcher, params, state)
        instrumented.get(params.environment)
        def result = ExecutionResult.newExecutionResult().data("ok").build()
        execContext.onCompleted(result, null)
        observation.complete(GraphQLRequestOutcome.SUCCESS, result, null)

        then:
        observedBaggage == "acme"
        spans.finishedSpanItems.size() == 1
        spans.finishedSpanItems[0].spanId == observedSpan
        spans.finishedSpanItems[0].kind == SpanKind.SERVER
    }

    void "DataFetcherResult with errors marks the field span as ERROR"() {
        given:
        def state = instrumentation.createState(null)
        def execContext = instrumentation.beginExecution(executionParameters(), state)
        def params = parameters()

        when:
        def fieldContext = instrumentation.beginFieldFetching(params, state)
        def dfr = DataFetcherResult.newResult().data("partial")
                .error(graphql.GraphqlErrorBuilder.newError().message("boom").build()).build()
        fieldContext.onCompleted(dfr, null)
        execContext.onCompleted(ExecutionResult.newExecutionResult().data(null).build(), null)

        then:
        spans.finishedSpanItems.find { it.name == "Subscription.ticks" }.status.statusCode == StatusCode.ERROR
    }

    void "the span of a request ends when its result completes, with its outcome"() {
        given:
        def observation = instrumentation.observe(GraphQLRequest.builder("{ ticks }").build())

        when: "the execution never ends, as when a resolver hangs"
        instrumentation.beginExecution(executionParameters(observation), instrumentation.createState(null))
        observation.complete(outcome, null, null)

        then:
        spans.finishedSpanItems.size() == 1
        spans.finishedSpanItems[0].attributes.get(AttributeKey.stringKey("graphql.outcome")) == outcome.name()
        spans.finishedSpanItems[0].status.statusCode == status

        where:
        outcome                            | status
        GraphQLRequestOutcome.SUCCESS      | StatusCode.UNSET
        GraphQLRequestOutcome.TIMEOUT      | StatusCode.ERROR
        GraphQLRequestOutcome.REJECTED     | StatusCode.ERROR
        GraphQLRequestOutcome.CANCELLED    | StatusCode.UNSET
    }

    void "the span of a field whose data fetcher still blocks ends with a request that is over: #outcome"() {
        given:
        def state = instrumentation.createState(null)
        def observation = instrumentation.observe(GraphQLRequest.builder("{ ticks }").build())
        instrumentation.beginExecution(executionParameters(observation), state)
        def fetch = instrumentation.beginFieldFetching(parameters(), state)

        when: "the request is over, and the data fetcher has not returned"
        observation.complete(outcome, null, new RuntimeException())

        then: "no span is left open, and that of the field ends first"
        spans.finishedSpanItems.size() == 2
        spans.finishedSpanItems[0].parentSpanId == spans.finishedSpanItems[1].spanId

        when: "the data fetcher returns after all"
        fetch.onCompleted("late", null)

        then:
        spans.finishedSpanItems.size() == 2

        where:
        outcome << [GraphQLRequestOutcome.TIMEOUT, GraphQLRequestOutcome.CANCELLED]
    }

    void "the span of a field that begins as its request ends is not left open"() {
        given:
        def state = instrumentation.createState(null)
        def observation = instrumentation.observe(GraphQLRequest.builder("{ ticks }").build())
        instrumentation.beginExecution(executionParameters(observation), state)
        observation.complete(GraphQLRequestOutcome.TIMEOUT, null, new RuntimeException())

        when:
        instrumentation.beginFieldFetching(parameters(), state)

        then:
        spans.finishedSpanItems.size() == 2
    }

    void "the span of a field of an event ends once the field has a value, or else with the subscription"() {
        given: "a subscription whose result, the stream of its events, is complete, and with it its request"
        def state = instrumentation.createState(null)
        def observation = instrumentation.observe(GraphQLRequest.builder("subscription { ticks }").build())
        def execution = executionParameters(observation)
        def result = ExecutionResult.newExecutionResult().data(Flux.never()).build()
        instrumentation.beginExecution(execution, state).onCompleted(result, null)
        result = instrumentation.instrumentExecutionResult(result, execution, state).join()
        def events = Flux.from(result.getData()).subscribe()
        observation.complete(GraphQLRequestOutcome.SUCCESS, result, null)

        when:
        def first = instrumentation.beginFieldFetching(parameters(), state)

        then: "only the span of the request has ended"
        spans.finishedSpanItems.size() == 1

        when:
        first.onCompleted("value", null)

        then:
        spans.finishedSpanItems.size() == 2

        when: "the client goes away while a field of the next event is fetched"
        instrumentation.beginFieldFetching(parameters(), state)
        events.dispose()

        then:
        spans.finishedSpanItems.size() == 3

        when: "a field begins as the client goes away"
        instrumentation.beginFieldFetching(parameters(), state)

        then:
        spans.finishedSpanItems.size() == 4
    }

    void "a failed batch records the type of its exception, without its message"() {
        given:
        def loaderTracing = new GraphQLDataLoaderTracing(openTelemetry(spans), new GraphQLTracingConfiguration())
        def loader = Stub(DataLoader) { getName() >> "authors" }

        when:
        def ctx = loaderTracing.beginBatchLoader(loader, ["k1"], BatchLoaderEnvironment.newBatchLoaderEnvironment().build())
        ctx.onDispatched()
        ctx.onCompleted(null, new CompletionException(new IllegalArgumentException("secret argument")))

        then:
        def batchSpan = spans.finishedSpanItems.find { it.name == "dataloader authors" }
        batchSpan.status.statusCode == StatusCode.ERROR
        batchSpan.status.description == ""
        batchSpan.attributes.get(AttributeKey.stringKey("exception.type")) == IllegalArgumentException.name
        batchSpan.events.isEmpty()
    }

    void "DataLoaderTracing propagates operation context and baggage and records batch span"() {
        given:
        def openTelemetry = openTelemetry(spans)
        def loaderTracing = new GraphQLDataLoaderTracing(openTelemetry, new GraphQLTracingConfiguration())
        def parentSpan = openTelemetry.getTracer("test").spanBuilder("op").startSpan()
        def opContext = Baggage.builder().put("region", "eu").build().storeInContext(Context.root().with(parentSpan))
        def gqlContext = GraphQLContext.newContext().of(GraphQLTracingInstrumentation.TRACE_CONTEXT_KEY, opContext).build()
        def env = BatchLoaderEnvironment.newBatchLoaderEnvironment().context(gqlContext).build()
        def loader = Stub(DataLoader) { getName() >> "Book.author" }

        when:
        def ctx = loaderTracing.beginBatchLoader(loader, ["k1", "k2"], env)
        String bag = Baggage.current().getEntryValue("region")
        String parentId = Span.current().spanContext.spanId
        ctx.onDispatched()
        ctx.onCompleted(["v1", "v2"], null)
        parentSpan.end()

        then:
        bag == "eu"
        def batchSpan = spans.finishedSpanItems.find { it.name == "dataloader Book.author" }
        batchSpan != null
        batchSpan.spanId == parentId
        batchSpan.parentSpanId == parentSpan.spanContext.spanId
    }

    void "a batch whose data loader gives no GraphQL context is a child of the operation that loaded its keys, wherever it is dispatched"() {
        given:
        def openTelemetry = openTelemetry(spans)
        def loaderTracing = new GraphQLDataLoaderTracing(openTelemetry, new GraphQLTracingConfiguration())
        def operationSpan = openTelemetry.getTracer("test").spanBuilder("op").startSpan()
        def operation = Context.root().with(operationSpan)
        def fieldSpan = openTelemetry.getTracer("test").spanBuilder("field").setParent(operation).startSpan()
        def unrelated = openTelemetry.getTracer("test").spanBuilder("unrelated").startSpan()
        def loader = Stub(DataLoader) { getName() >> "authors" }
        def env = BatchLoaderEnvironment.newBatchLoaderEnvironment().build()

        when: "a data fetcher loads a key, in the propagated context of its field"
        PropagatedContext.empty().plus(new GraphQLTracingInstrumentation.ContextElement(operation.with(fieldSpan), operation)).propagate({
            loaderTracing.beginLoad(loader, "k1", null)
        } as java.util.function.Supplier)

        and: "the batch is dispatched later, with another span current"
        def scope = unrelated.makeCurrent()
        def ctx = loaderTracing.beginBatchLoader(loader, ["k1"], env)
        ctx.onDispatched()
        ctx.onCompleted(["v1"], null)
        scope.close()
        [fieldSpan, unrelated, operationSpan]*.end()

        then:
        def batchSpan = spans.finishedSpanItems.find { it.name == "dataloader authors" }
        batchSpan.parentSpanId == operationSpan.spanContext.spanId
        batchSpan.traceId == operationSpan.spanContext.traceId
    }

    void "the context of a batch is restored once, on the thread that dispatched it"() {
        given:
        def loaderTracing = new GraphQLDataLoaderTracing(openTelemetry(spans), new GraphQLTracingConfiguration())
        def loader = Stub(DataLoader) { getName() >> "authors" }
        def before = PropagatedContext.getOrEmpty()

        when:
        def ctx = loaderTracing.beginBatchLoader(loader, ["k1"], BatchLoaderEnvironment.newBatchLoaderEnvironment().build())
        boolean during = PropagatedContext.find().isPresent()
        Thread other = Thread.start { ctx.onDispatched() }
        other.join()
        boolean afterOtherThread = PropagatedContext.find().isPresent()
        ctx.onDispatched()
        ctx.onDispatched()

        then:
        during
        afterOtherThread
        PropagatedContext.getOrEmpty() == before
        !PropagatedContext.find().isPresent()
    }

    @CompileStatic
    private static OpenTelemetry openTelemetry(InMemorySpanExporter spans) {
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build()
        return OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build()
    }

    private static InstrumentationExecutionParameters executionParameters(Object... observations) {
        def input = ExecutionInput.newExecutionInput("{ ticks }").graphQLContext(observations.collectEntries { [(it.getClass()): it] }).build()
        return new InstrumentationExecutionParameters(input, null)
    }

    private static InstrumentationFieldFetchParameters parameters() {
        def field = GraphQLFieldDefinition.newFieldDefinition().name("ticks").type(Scalars.GraphQLInt).build()
        def type = GraphQLObjectType.newObject().name("Subscription").field(field).build()
        def environment = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
                .parentType(type)
                .fieldDefinition(field)
                .executionStepInfo(ExecutionStepInfo.newExecutionStepInfo().type(Scalars.GraphQLInt).path(ResultPath.parse("/ticks")).build())
                .build()
        return new InstrumentationFieldFetchParameters(null, { environment }, null, false)
    }
}
