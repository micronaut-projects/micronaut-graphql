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

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.function.Supplier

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

    void "the configurers are a view, which shows those added after it was obtained, even the first"() {
        given:
        Consumer<ExecutionInput.Builder> first = { it.operationName("first") }
        Consumer<ExecutionInput.Builder> second = { it.operationName("second") }
        GraphQLRequest request = GraphQLRequest.builder("{ hello }").build()

        when: "the view is obtained before any configurer is added"
        List<Consumer<ExecutionInput.Builder>> view = request.executionInputConfigurers
        request.configureExecutionInput(first)

        then:
        view == [first]

        when:
        request.configureExecutionInput(second)

        then:
        view == [first, second]

        when:
        view.add(first)

        then:
        thrown(UnsupportedOperationException)
    }

    void "two readers of a fresh request get views of one list, which both show a configurer added after"() {
        given:
        Consumer<ExecutionInput.Builder> configurer = { it.operationName("added") }
        int rounds = 2000
        int missed = 0
        ExecutorService executor = Executors.newFixedThreadPool(2)

        when: "in each round, two threads read the view of a new request at once, then one configurer is added"
        rounds.times {
            GraphQLRequest request = GraphQLRequest.builder("{ hello }").build()
            CyclicBarrier start = new CyclicBarrier(2)
            // futures, so that a reader that fails fails the spec
            List<CompletableFuture<List<Consumer<ExecutionInput.Builder>>>> readers = (1..2).collect {
                CompletableFuture.supplyAsync({
                    start.await(10, TimeUnit.SECONDS)
                    request.executionInputConfigurers
                } as Supplier, executor)
            }
            List<List<Consumer<ExecutionInput.Builder>>> views = readers*.get(10, TimeUnit.SECONDS)
            request.configureExecutionInput(configurer)
            assert views.size() == 2
            if (!views.every { it == [configurer] }) {
                missed++
            }
        }

        then:
        missed == 0

        cleanup:
        executor?.shutdownNow()
    }

    void "the configurers are applied to the execution input in the order they were added"() {
        given:
        GraphQLRequest request = GraphQLRequest.builder("{ hello }").build()
                .configureExecutionInput({ it.operationName("first") })
                .configureExecutionInput({ it.operationName("second") })
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput("{ hello }")

        when:
        request.applyExecutionInputConfigurers(builder)

        then:
        builder.build().operationName == "second"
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
