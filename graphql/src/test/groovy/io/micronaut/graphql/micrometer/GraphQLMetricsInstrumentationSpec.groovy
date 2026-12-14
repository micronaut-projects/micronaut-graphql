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
package io.micronaut.graphql.micrometer

import graphql.ExecutionResult
import graphql.GraphqlErrorBuilder
import graphql.Scalars
import graphql.execution.DataFetcherResult
import graphql.execution.ExecutionStepInfo
import graphql.execution.ResultPath
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.incremental.DelayedIncrementalPartialResult
import graphql.incremental.DelayedIncrementalPartialResultImpl
import graphql.incremental.IncrementalExecutionResultImpl
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLObjectType
import io.micrometer.core.instrument.MockClock
import io.micrometer.core.instrument.simple.SimpleConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import reactor.core.publisher.Sinks
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.TimeUnit

class GraphQLMetricsInstrumentationSpec extends Specification {

    MockClock clock = new MockClock()
    SimpleMeterRegistry registry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock)
    GraphQLMetricsInstrumentation instrumentation = new GraphQLMetricsInstrumentation(registry)

    void "uses MeterRegistry clock and records DataFetcherResult errors as ERROR"() {
        given:
        def state = instrumentation.createState(null)
        def execContext = instrumentation.beginExecution(null, state)
        def field = GraphQLFieldDefinition.newFieldDefinition().name("title").type(Scalars.GraphQLString).build()
        def type = GraphQLObjectType.newObject().name("Book").field(field).build()
        def env = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
                .parentType(type)
                .fieldDefinition(field)
                .executionStepInfo(ExecutionStepInfo.newExecutionStepInfo().type(Scalars.GraphQLString).path(ResultPath.parse("/title")).build())
                .build()
        def params = new InstrumentationFieldFetchParameters(null, { env }, null, false)

        when:
        def fieldCtx = instrumentation.beginFieldFetching(params, state)
        clock.add(Duration.ofMillis(25))
        fieldCtx.onCompleted(DataFetcherResult.newResult().data("ok")
                .error(GraphqlErrorBuilder.newError().message("partial error").build()).build(), null)
        clock.add(Duration.ofMillis(10))
        execContext.onCompleted(ExecutionResult.newExecutionResult().data([title: "ok"])
                .addError(GraphqlErrorBuilder.newError().message("partial error").build()).build(), null)

        then:
        def dfTimer = registry.find(GraphQLMetrics.DATA_FETCHER).tag(GraphQLMetrics.OUTCOME_TAG, GraphQLMetrics.ERROR).timer()
        dfTimer != null
        dfTimer.totalTime(TimeUnit.MILLISECONDS) == 25d
        def reqTimer = registry.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, GraphQLMetrics.PARTIAL).timer()
        reqTimer != null
        reqTimer.totalTime(TimeUnit.MILLISECONDS) == 35d
    }

    void "records aborted operation once via instrumentExecutionResult"() {
        given:
        def state = instrumentation.createState(null)
        def execContext = instrumentation.beginExecution(null, state)
        def aborted = ExecutionResult.newExecutionResult()
                .addError(GraphqlErrorBuilder.newError().message("max depth exceeded").build())
                .build()

        when:
        clock.add(Duration.ofMillis(5))
        instrumentation.instrumentExecutionResult(aborted, null, state).join()
        execContext.onCompleted(aborted, null)

        then:
        registry.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, GraphQLMetrics.REQUEST_ERROR).timer().count() == 1L
    }

    void "keeps request timer open until incremental result publisher completes"() {
        given:
        def state = instrumentation.createState(null)
        def execContext = instrumentation.beginExecution(null, state)
        Sinks.Many<DelayedIncrementalPartialResult> sink = Sinks.many().unicast().onBackpressureBuffer()
        ExecutionResult initial = IncrementalExecutionResultImpl.newIncrementalExecutionResult()
                .data([book: [title: "Title 1"]])
                .incrementalItemPublisher(sink.asFlux())
                .build()

        when:
        clock.add(Duration.ofMillis(10))
        def tracked = (IncrementalExecutionResultImpl) instrumentation.instrumentExecutionResult(initial, null, state).join()
        execContext.onCompleted(initial, null)

        then:
        registry.find(GraphQLMetrics.REQUEST).timer() == null

        when:
        def emitted = []
        tracked.incrementalItemPublisher.subscribe(new org.reactivestreams.Subscriber<DelayedIncrementalPartialResult>() {
            @Override void onSubscribe(org.reactivestreams.Subscription s) { s.request(Long.MAX_VALUE) }
            @Override void onNext(DelayedIncrementalPartialResult item) { emitted << item }
            @Override void onError(Throwable t) {}
            @Override void onComplete() {}
        })
        clock.add(Duration.ofMillis(40))
        sink.tryEmitNext(DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult().hasNext(false).build())
        sink.tryEmitComplete()

        then:
        emitted.size() == 1
        def timer = registry.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, GraphQLMetrics.SUCCESS).timer()
        timer != null
        timer.count() == 1L
        timer.totalTime(TimeUnit.MILLISECONDS) == 50.0d
    }

    void "a deferred fragment that fails makes the outcome of a clean initial result PARTIAL"() {
        given:
        def state = instrumentation.createState(null)
        def execContext = instrumentation.beginExecution(null, state)
        Sinks.Many<DelayedIncrementalPartialResult> sink = Sinks.many().unicast().onBackpressureBuffer()
        ExecutionResult initial = IncrementalExecutionResultImpl.newIncrementalExecutionResult()
                .data([book: [title: "Title 1"]])
                .incrementalItemPublisher(sink.asFlux())
                .build()
        def tracked = (IncrementalExecutionResultImpl) instrumentation.instrumentExecutionResult(initial, null, state).join()
        execContext.onCompleted(initial, null)

        when:
        def emitted = reactor.core.publisher.Flux.from(tracked.incrementalItemPublisher).collectList().toFuture()
        sink.tryEmitNext(DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                .incrementalItems([graphql.incremental.DeferPayload.newDeferredItem()
                        .path(["book"])
                        .data([failing: null])
                        .errors([GraphqlErrorBuilder.newError().message("failed").build()])
                        .build()])
                .hasNext(false)
                .build())
        sink.tryEmitComplete()

        then:
        emitted.join().size() == 1
        registry.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, GraphQLMetrics.PARTIAL).timer()?.count() == 1L
        registry.find(GraphQLMetrics.REQUEST).tag(GraphQLMetrics.OUTCOME_TAG, GraphQLMetrics.SUCCESS).timer() == null
    }
}
