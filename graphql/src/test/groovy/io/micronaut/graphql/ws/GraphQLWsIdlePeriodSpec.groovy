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

class GraphQLWsIdlePeriodSpec extends Specification {

    void "the timer of an earlier idle period does not close the connection after an operation ran and the timer was rearmed"() {
        given:
        def state = new GraphQLWsHandler.SessionState()

        when: "the connection is idle, and an operation starts and completes before the timer's callback checks"
        long stale = state.newIdlePeriod()
        state.newIdlePeriod()
        state.operations.put("1", Disposables.single())
        state.operations.remove("1")
        long current = state.newIdlePeriod()

        then: "only the current timer may close it"
        !state.isIdleSince(stale)
        state.isIdleSince(current)
    }

    void "a running operation keeps the connection open"() {
        given:
        def state = new GraphQLWsHandler.SessionState()
        long period = state.newIdlePeriod()

        when:
        state.operations.put("1", Disposables.single())

        then:
        !state.isIdleSince(period)
    }
}
