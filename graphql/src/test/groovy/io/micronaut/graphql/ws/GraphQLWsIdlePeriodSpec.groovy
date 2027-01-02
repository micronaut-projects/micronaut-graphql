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
package io.micronaut.graphql.ws

import reactor.core.Disposables
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.Delayed
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class GraphQLWsIdlePeriodSpec extends Specification {

    void "the timer of an earlier idle period does not close the connection after an operation ran and the timer was rearmed"() {
        given:
        def state = new GraphQLWsHandler.SessionState()

        when: "the connection is idle, and an operation starts and completes before the timer's callback checks"
        long stale = state.newIdlePeriod()
        def operation = Disposables.single()
        state.admit("1", operation)
        state.operations.remove("1", operation)
        long current = state.newIdlePeriod()

        then: "only the current timer may close it"
        !state.claimIdleClose(stale)
        state.claimIdleClose(current)
    }

    void "a timer installed after the timer of a later period is cancelled, and does not replace it"() {
        given:
        def state = new GraphQLWsHandler.SessionState()
        long earlier = state.newIdlePeriod()
        long later = state.newIdlePeriod()
        def laterTimer = new Timer()
        def earlierTimer = new Timer()

        when: "the later call installs its timer first"
        state.installIdleTimer(later, laterTimer)
        state.installIdleTimer(earlier, earlierTimer)

        then:
        earlierTimer.cancelled
        !laterTimer.cancelled
        state.claimIdleClose(later)
    }

    void "once the idle close is claimed, no operation is admitted"() {
        given:
        def state = new GraphQLWsHandler.SessionState()
        long period = state.newIdlePeriod()

        when:
        boolean claimed = state.claimIdleClose(period)

        then:
        claimed
        state.admit("1", Disposables.single()) == GraphQLWsHandler.SessionState.Admission.CLOSING
        state.operations.isEmpty()
    }

    void "once an operation is admitted, the idle close cannot be claimed"() {
        given:
        def state = new GraphQLWsHandler.SessionState()
        long period = state.newIdlePeriod()

        when:
        def admission = state.admit("1", Disposables.single())

        then:
        admission == GraphQLWsHandler.SessionState.Admission.ADMITTED
        !state.claimIdleClose(period)
        state.admit("1", Disposables.single()) == GraphQLWsHandler.SessionState.Admission.DUPLICATE
    }

    static class Timer extends CompletableFuture<Object> implements ScheduledFuture<Object> {
        boolean getCancelled() {
            return isCancelled()
        }

        @Override
        long getDelay(TimeUnit unit) {
            return 0
        }

        @Override
        int compareTo(Delayed other) {
            return 0
        }
    }
}
