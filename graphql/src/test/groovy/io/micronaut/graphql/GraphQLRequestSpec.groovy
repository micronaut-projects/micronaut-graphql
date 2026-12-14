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
import spock.lang.Specification

import java.util.function.Consumer

class GraphQLRequestSpec extends Specification {

    void "the requests built from one builder do not share the configurers added to one of them"() {
        given:
        Consumer<ExecutionInput.Builder> original = { it.operationName("original") }
        Consumer<ExecutionInput.Builder> added = { it.operationName("added") }
        GraphQLRequest configured = GraphQLRequest.builder("{ hello }").build().configureExecutionInput(original)
        GraphQLRequest.Builder builder = configured.mutate()

        when:
        GraphQLRequest first = builder.build()
        GraphQLRequest second = builder.build()
        first.configureExecutionInput(added)

        then:
        first.executionInputConfigurers == [original, added]
        second.executionInputConfigurers == [original]
        configured.executionInputConfigurers == [original]

        when: 'a request built later from the builder'
        GraphQLRequest third = builder.build()

        then:
        third.executionInputConfigurers == [original]
    }

    void "a configurer added to a request is not added to the request it was derived from"() {
        given:
        Consumer<ExecutionInput.Builder> original = { it.operationName("original") }
        GraphQLRequest configured = GraphQLRequest.builder("{ hello }").build().configureExecutionInput(original)

        when:
        GraphQLRequest derived = configured.mutate().build().configureExecutionInput({ it.operationName("derived") })

        then:
        configured.executionInputConfigurers == [original]
        derived.executionInputConfigurers.size() == 2
    }
}
