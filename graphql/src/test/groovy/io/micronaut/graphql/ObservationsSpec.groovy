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
import graphql.GraphqlErrorBuilder
import graphql.incremental.DeferPayload
import graphql.incremental.DelayedIncrementalPartialResult
import graphql.incremental.DelayedIncrementalPartialResultImpl
import graphql.incremental.IncrementalExecutionResult
import graphql.incremental.IncrementalExecutionResultImpl
import io.micronaut.core.propagation.PropagatedContext
import reactor.core.publisher.Flux
import reactor.core.publisher.FluxSink
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.lang.ref.WeakReference

class ObservationsSpec extends Specification {

    void "a deferred payload is not kept once it is delivered, and the errors of each are counted once"() {
        given:
        List<ExecutionResult> results = []
        GraphQLRequestObserver.Observation observation = { outcome, result, error -> results << result }
        Observations observations = new Observations([observation], PropagatedContext.empty())
        FluxSink<DelayedIncrementalPartialResult> sink = null
        IncrementalExecutionResult initial = IncrementalExecutionResultImpl.newIncrementalExecutionResult()
                .data([title: "Matter"])
                .hasNext(true)
                .incrementalItemPublisher(Flux.create({ sink = it }, FluxSink.OverflowStrategy.IGNORE))
                .build()
        IncrementalExecutionResult observed = observations.untilLastPayload(initial) as IncrementalExecutionResult
        int delivered = 0
        Flux.from(observed.incrementalItemPublisher).subscribe { delivered++ }

        when: "a payload is delivered, and the next is pending"
        WeakReference<DelayedIncrementalPartialResult> first = deliver(sink, "first", true)

        then:
        delivered == 1
        new PollingConditions(timeout: 10).eventually {
            System.gc()
            assert first.get() == null
        }

        when: "the final payload is delivered, and the payloads end from outside too"
        DelayedIncrementalPartialResult last = payload("last", false)
        sink.next(last)
        observations.end(initial.incrementalItemPublisher, last)
        sink.complete()

        then:
        delivered == 2
        results.size() == 1
        results[0].errors*.message == ["first", "last"]
    }

    private static WeakReference<DelayedIncrementalPartialResult> deliver(FluxSink<DelayedIncrementalPartialResult> sink, String message, boolean hasNext) {
        DelayedIncrementalPartialResult payload = payload(message, hasNext)
        sink.next(payload)
        return new WeakReference<>(payload)
    }

    private static DelayedIncrementalPartialResult payload(String message, boolean hasNext) {
        return DelayedIncrementalPartialResultImpl.newIncrementalExecutionResult()
                .incrementalItems([DeferPayload.newDeferredItem()
                                           .errors([GraphqlErrorBuilder.newError().message(message).build()])
                                           .build()])
                .hasNext(hasNext)
                .build()
    }
}
