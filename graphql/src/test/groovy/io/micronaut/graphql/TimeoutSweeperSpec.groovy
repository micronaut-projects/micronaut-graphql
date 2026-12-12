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
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TimeoutSweeperSpec extends Specification {

    @AutoCleanup
    TimeoutSweeper sweeper = new TimeoutSweeper(Duration.ofMillis(50))

    void "the tick is a tenth of the timeout, within bounds: #timeout"() {
        expect:
        TimeoutSweeper.tick(timeout.toNanos()) == expected.toNanos()

        where:
        timeout                | expected
        Duration.ofMillis(200) | Duration.ofMillis(20)
        Duration.ofSeconds(30) | Duration.ofMillis(50)
        Duration.ofMillis(5)   | Duration.ofMillis(2)
        Duration.ZERO          | Duration.ofMillis(2)
    }

    void "an operation past its deadline is completed with a timeout error and cancelled, and one that completed is left alone"() {
        given:
        Operation slow = new Operation()
        Operation fast = new Operation()

        when:
        long started = System.nanoTime()
        slow.register(sweeper, Duration.ofMillis(100))
        fast.register(sweeper, Duration.ofMillis(100))
        ExecutionResult answer = ExecutionResult.newExecutionResult().data("fast").build()
        fast.result.complete(answer)
        ExecutionResult timedOut = slow.result.get(5, TimeUnit.SECONDS)
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        then:
        timedOut.errors[0].errorType == GraphQLErrorType.TIMEOUT
        timedOut.errors[0].message == "The operation did not complete within PT0.1S"
        elapsed >= 100
        elapsed < 100 + 10 + 500
        slow.input.cancelled
        !slow.entry.holdsResult()

        and:
        fast.result.get().is(answer)
        !fast.input.cancelled
        !fast.entry.holdsResult()
    }

    void "operations registered from many threads at once are all either completed or timed out"() {
        given:
        int threads = 8
        int perThread = 5_000
        List<List<Operation>> operations = (0..<threads).collect { [] }
        CountDownLatch go = new CountDownLatch(1)

        when:
        List<Thread> registering = (0..<threads).collect { int t ->
            Thread.start {
                go.await()
                for (int i = 0; i < perThread; i++) {
                    Operation operation = new Operation()
                    operation.register(sweeper, Duration.ofMillis(100))
                    if (i % 10 != 0) {
                        operation.result.complete(ExecutionResult.newExecutionResult().data(i).build())
                    }
                    operations[t].add(operation)
                }
            }
        }
        go.countDown()
        registering*.join()
        List<Operation> all = operations.flatten() as List<Operation>

        then:
        new PollingConditions(timeout: 10, delay: 0.1).eventually {
            assert all.every { it.result.done }
        }
        all.findAll { it.input.cancelled }.size() == threads * perThread / 10
        all.every { op -> op.input.cancelled == (op.result.get().errors.size() == 1) }
        all.every { !it.entry.holdsResult() }

        and: "the sweeper stops once the list is empty"
        new PollingConditions(timeout: 10, delay: 0.1).eventually {
            assert !sweeper.running
        }
    }

    void "a stopped sweeper starts again for the next operation"() {
        given:
        Operation first = new Operation()
        first.register(sweeper, Duration.ofMillis(20))
        first.result.get(5, TimeUnit.SECONDS)
        new PollingConditions(timeout: 10, delay: 0.05).eventually {
            assert !sweeper.running
        }

        when:
        Operation second = new Operation()
        second.register(sweeper, Duration.ofMillis(20))

        then:
        sweeper.running
        second.result.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
    }

    void "a closed sweeper stops and times out nothing more"() {
        given:
        Operation operation = new Operation()
        operation.register(sweeper, Duration.ofMillis(100))

        when:
        sweeper.close()

        then:
        new PollingConditions(timeout: 10, delay: 0.05).eventually {
            assert sweeper.terminated
        }
        !sweeper.running

        when:
        Thread.sleep(300)

        then:
        !operation.result.done
    }

    /**
     * An operation as the executor registers it: its result lets go of the entry when it completes.
     */
    static class Operation {
        final CompletableFuture<ExecutionResult> result = new CompletableFuture<>()
        final ExecutionInput input = ExecutionInput.newExecutionInput().query("{ hello }").build()
        TimeoutSweeper.Entry entry

        void register(TimeoutSweeper sweeper, Duration timeout) {
            TimeoutSweeper.Entry registered = sweeper.register(result, input, timeout)
            entry = registered
            result.whenComplete { r, e -> registered.done() }
        }
    }
}
