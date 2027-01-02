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
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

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
        fast.complete(answer)
        ExecutionResult timedOut = slow.result.get(5, TimeUnit.SECONDS)
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        then:
        timedOut.errors[0].errorType == GraphQLErrorType.TIMEOUT
        timedOut.errors[0].message == "The operation did not complete within PT0.1S"
        elapsed >= 100
        elapsed < 100 + 10 + 500
        !slow.entry.holdsResult()

        and: "the input is cancelled after the result completes"
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert slow.input.cancelled
        }

        and:
        fast.result.get().is(answer)
        !fast.input.cancelled
        !fast.entry.holdsResult()
    }

    void "an operation past its deadline has the pending values of its data fetchers cancelled"() {
        given:
        Operation slow = new Operation()
        slow.input.graphQLContext.put(InFlightFetches.KEY, new InFlightFetches())
        CompletableFuture<String> pending = new CompletableFuture<>()
        InFlightFetches.register(slow.input.graphQLContext, pending)

        when:
        slow.register(sweeper, Duration.ofMillis(50))

        then:
        slow.result.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert pending.cancelled
        }
    }

    void "operations registered from many threads at once are all either completed or timed out"() {
        given:
        int threads = 8
        int perThread = 5_000
        List<List<Operation>> operations = (0..<threads).collect { [] }
        CountDownLatch go = new CountDownLatch(1)
        Queue<Throwable> failures = new ConcurrentLinkedQueue<>()

        when:
        List<Thread> registering = (0..<threads).collect { int t ->
            Thread.start {
                try {
                    go.await()
                    for (int i = 0; i < perThread; i++) {
                        Operation operation = new Operation()
                        operation.register(sweeper, Duration.ofMillis(100))
                        if (i % 10 != 0) {
                            // loses to the sweeper if this thread pauses past the timeout
                            operation.won = operation.complete(ExecutionResult.newExecutionResult().data(i).build())
                        }
                        operations[t].add(operation)
                    }
                } catch (Throwable e) {
                    // join() does not pass on what a thread throws
                    failures.add(e)
                }
            }
        }
        go.countDown()
        registering*.join()
        List<Operation> all = operations.flatten() as List<Operation>

        then: "every thread registered all its operations"
        failures.empty
        all.size() == threads * perThread

        and: "every operation completes, and every one whose own completion did not win is timed out and cancelled after"
        all.count { it.won } <= threads * perThread * 9 / 10
        new PollingConditions(timeout: 10, delay: 0.1).eventually {
            assert all.every { it.result.done }
            assert all.every { op -> op.input.cancelled == !op.won }
        }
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

    void "closing the sweeper ends the operations in flight and those registered after, and stops it"() {
        given:
        Operation inFlight = new Operation()
        inFlight.register(sweeper, Duration.ofSeconds(30))

        when:
        sweeper.close()

        then:
        new PollingConditions(timeout: 10, delay: 0.05).eventually {
            assert sweeper.terminated
            assert inFlight.input.cancelled
        }
        !sweeper.running
        inFlight.result.get().errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        inFlight.result.get().errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
        !inFlight.entry.timedOut
        inFlight.entry.ended
        !inFlight.entry.holdsResult()

        when:
        Operation late = new Operation()
        late.register(sweeper, Duration.ofSeconds(30))

        then:
        late.result.get(5, TimeUnit.SECONDS).errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
        late.result.get().errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert late.input.cancelled
        }
    }

    void "closing waits for the operations in flight to be ended, so that what ending them releases is released before it returns"() {
        given: "a shutdown completer that ends each operation a while after it is handed over"
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>()
        sweeper.register(result, null, Duration.ofSeconds(30))
        sweeper.shutdownCompleter = { Runnable task ->
            Thread.ofVirtual().start {
                Thread.sleep(300)
                task.run()
            }
        } as Executor

        when:
        sweeper.close()

        then:
        result.done
        result.get().errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
    }

    void "closing waits for the operations in flight no longer than the close wait"() {
        given: "a shutdown completer that never ends the operations"
        TimeoutSweeper waiting = new TimeoutSweeper(Duration.ofMillis(50), TimeoutSweeper.defaultCompleter(), Duration.ofMillis(200))
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>()
        waiting.register(result, null, Duration.ofSeconds(30))
        waiting.shutdownCompleter = { Runnable task -> } as Executor

        when:
        long started = System.nanoTime()
        waiting.close()
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        then:
        elapsed < 2000
        !result.done
    }

    void "closing stops each operation in flight, as a timeout does, before ending it"() {
        given: "a stopper that holds what it is given, and a shutdown completer that never ends the operations"
        Queue<Runnable> stops = new ConcurrentLinkedQueue<>()
        TimeoutSweeper stopping = new TimeoutSweeper(Duration.ofMillis(50), TimeoutSweeper.defaultCompleter(), Duration.ofMillis(100),
                { Runnable task -> stops.add(task) } as Executor)
        stopping.shutdownCompleter = { Runnable task -> } as Executor
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>()
        AtomicInteger stopped = new AtomicInteger()
        stopping.register(result, null, Duration.ofSeconds(30), { stopped.incrementAndGet() } as Runnable)

        when:
        stopping.close()

        then: "the operation is handed to the stopper, though it is not ended yet"
        stops.size() == 1
        !result.done

        when:
        stops.poll().run()

        then:
        stopped.get() == 1
    }

    void "what works on a pending value is stopped once the value is ended, when the stopper takes nothing"() {
        given:
        TimeoutSweeper refused = new TimeoutSweeper(Duration.ofMillis(50), TimeoutSweeper.defaultCompleter(), Duration.ofMillis(500),
                { Runnable task -> throw new RejectedExecutionException("full") } as Executor)
        Queue<String> calls = new ConcurrentLinkedQueue<>()
        CountDownLatch stopped = new CountDownLatch(1)

        when:
        refused.watch(new CompletableFuture<>(), timeout, { type -> calls.add(type as String) }, {
            calls.add("stopped")
            stopped.countDown()
        })
        if (closing) {
            refused.close()
        }

        then:
        stopped.await(5, TimeUnit.SECONDS)
        calls as List == [ended, "stopped"]

        cleanup:
        refused.close()

        where:
        timeout                | closing || ended
        Duration.ofMillis(200) | false   || "TIMEOUT"
        Duration.ofHours(1)    | true    || "UNAVAILABLE"
    }

    void "an operation whose completion blocks does not hold up the timeout of another"() {
        given:
        TimeoutSweeper sweeper = new TimeoutSweeper(Duration.ofMillis(50), TimeoutSweeper.defaultCompleter())
        CountDownLatch release = new CountDownLatch(1)
        CountDownLatch blocking = new CountDownLatch(1)
        Operation blocked = new Operation()
        blocked.result.whenComplete { r, e ->
            blocking.countDown()
            release.await(30, TimeUnit.SECONDS)
        }
        blocked.register(sweeper, Duration.ofMillis(20))
        Operation other = new Operation()

        when:
        assert blocking.await(5, TimeUnit.SECONDS)
        other.register(sweeper, Duration.ofMillis(20))

        then: "the second operation times out while the first one's callback is still running"
        other.result.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
        release.count == 1

        cleanup:
        release.countDown()
        sweeper.close()
    }

    void "the default completer runs each timeout on a virtual thread of its own, which no resolver can hold"() {
        given:
        CompletableFuture<Thread> ran = new CompletableFuture<>()

        when:
        TimeoutSweeper.defaultCompleter().execute { ran.complete(Thread.currentThread()) }

        then:
        ran.get(5, TimeUnit.SECONDS).virtual
        !ran.get().is(Thread.currentThread())
    }

    void "an operation that registers after a walk read the tail keeps the short tick, though the walk finds no short operation"() {
        given: "once the first walk has read the tail, the short operation that shortened the tick completes, and another short operation registers, which needs no shorter tick than the sweeper has"
        Operation first = new Operation()
        Operation late = new Operation()
        AtomicLong tickWhenRegistering = new AtomicLong()
        AtomicLong firstRescheduledTick = new AtomicLong()
        CountDownLatch registered = new CountDownLatch(1)
        CountDownLatch rescheduled = new CountDownLatch(1)
        sweeper.afterReschedule = { long tick ->
            sweeper.afterReschedule = null
            firstRescheduledTick.set(tick)
            rescheduled.countDown()
        }
        sweeper.afterSnapshot = {
            sweeper.afterSnapshot = null
            while (first.entry == null) {
                // the first walk can start before register returns
                Thread.onSpinWait()
            }
            first.complete(ExecutionResult.newExecutionResult().data("first").build())
            tickWhenRegistering.set(sweeper.tickNanos())
            late.register(sweeper, Duration.ofMillis(5))
            registered.countDown()
        }
        first.register(sweeper, Duration.ofMillis(5))

        when:
        assert registered.await(5, TimeUnit.SECONDS)
        assert rescheduled.await(5, TimeUnit.SECONDS)

        then: "the walk that did not see it keeps the short tick, rather than relax it to the longest"
        tickWhenRegistering.get() == TimeUnit.MILLISECONDS.toNanos(TimeoutSweeper.MIN_TICK_MILLIS)
        firstRescheduledTick.get() == TimeUnit.MILLISECONDS.toNanos(TimeoutSweeper.MIN_TICK_MILLIS)

        and: "it times out"
        late.result.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
    }

    void "closing while a sweep is still running ends the operations in flight once the sweep ends"() {
        given: "a completer that takes no task, so that the sweep ends operations itself, and an operation whose completion blocks"
        TimeoutSweeper inline = new TimeoutSweeper(Duration.ofMillis(50), { Runnable task -> throw new RejectedExecutionException() } as Executor,
                Duration.ofMillis(50))
        CountDownLatch release = new CountDownLatch(1)
        CountDownLatch blocking = new CountDownLatch(1)
        Operation waiting = new Operation()
        waiting.register(inline, Duration.ofSeconds(30))
        Operation blocked = new Operation()
        blocked.result.whenComplete { r, e ->
            blocking.countDown()
            release.await(30, TimeUnit.SECONDS)
        }
        blocked.register(inline, Duration.ofMillis(5))
        assert blocking.await(5, TimeUnit.SECONDS)

        when: "the sweeper closes while the sweep blocks"
        inline.close()

        then: "closing has waited, and the operation in flight is not ended yet"
        !waiting.result.done

        when:
        release.countDown()

        then: "it is ended once the sweep ends"
        waiting.result.get(5, TimeUnit.SECONDS).errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert waiting.input.cancelled
            assert inline.terminated
        }

        cleanup:
        release.countDown()
    }

    void "a shorter timeout than the sweeper has seen shortens its tick and brings its next sweep forward"() {
        given:
        Operation slow = new Operation()
        slow.register(sweeper, Duration.ofSeconds(10))

        expect:
        sweeper.tickNanos() == TimeUnit.MILLISECONDS.toNanos(50)

        when:
        Operation quick = new Operation()
        quick.register(sweeper, Duration.ofMillis(5))

        then:
        sweeper.tickNanos() == TimeUnit.MILLISECONDS.toNanos(2) || quick.entry.timedOut
        sweeper.nextSweepNanos() <= TimeUnit.MILLISECONDS.toNanos(2) || quick.entry.timedOut
        quick.result.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
        !slow.result.done
    }

    void "the entry of a finished operation that is still held does not hold the ones after it: #position"() {
        given: "no walk unlinks an entry until the link was checked"
        CountDownLatch checked = new CountDownLatch(1)
        sweeper.afterSnapshot = { checked.await(5, TimeUnit.SECONDS) }

        and: "an operation in flight keeps the entries after it from becoming the first of the list"
        Operation first = new Operation()
        if (position == "in the middle") {
            first.register(sweeper, Duration.ofSeconds(30))
        }
        Operation held = new Operation()
        held.register(sweeper, Duration.ofSeconds(30))
        TimeoutSweeper.Entry entry = held.entry

        when: "it finishes, and other operations register after it"
        entry.complete()
        entry.done()
        List<Operation> later = (1..5).collect {
            Operation operation = new Operation()
            operation.register(sweeper, Duration.ofSeconds(30))
            operation
        }

        then:
        entry.isLinked()

        when: "those finish too, and another is the last of the list"
        checked.countDown()
        later.each {
            it.entry.complete()
            it.entry.done()
        }
        new Operation().register(sweeper, Duration.ofSeconds(30))

        then:
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert !entry.isLinked()
            assert later.every { !it.entry.isLinked() || it.is(later.last()) }
        }

        cleanup:
        checked.countDown()

        where:
        position << ["at the start", "in the middle"]
    }

    void "a timeout too long or too negative for nanoseconds is clamped: #timeout"() {
        given:
        Operation operation = new Operation()

        when:
        operation.register(sweeper, timeout)

        then:
        noExceptionThrown()
        if (expired) {
            assert operation.result.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
        } else {
            Thread.sleep(100)
            assert !operation.result.done
        }

        where:
        timeout                          | expired
        Duration.ofDays(-365L * 400)     | true
        Duration.ofSeconds(Long.MIN_VALUE) | true
        Duration.ofDays(365L * 400)      | false
        Duration.ofSeconds(Long.MAX_VALUE) | false
    }

    void "once the sweeper has claimed an operation, the operation's own result is dropped, however long the completer takes"() {
        given: "a completer that holds the timeouts until released"
        Queue<Runnable> held = new ConcurrentLinkedQueue<>()
        TimeoutSweeper holding = new TimeoutSweeper(Duration.ofMillis(50), { Runnable task -> held.add(task) } as Executor)
        Operation operation = new Operation()
        operation.register(holding, Duration.ofMillis(20))

        when: "the sweeper hands the timeout to the completer"
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert held.size() == 1
        }

        then: "the fetch that finishes meanwhile cannot complete the result"
        !operation.complete(ExecutionResult.newExecutionResult().data("late").build())
        !operation.result.done

        when:
        held.poll().run()

        then: "the result is the timeout's, and the execution is cancelled"
        operation.result.get().errors[0].errorType == GraphQLErrorType.TIMEOUT
        operation.input.cancelled

        cleanup:
        holding.close()
    }

    void "an operation that shortens the tick while another starts the sweeper keeps the shorter tick"() {
        given: "a registration with a long timeout has claimed the start of the sweeper, and not started it yet"
        sweeper.@running.set(true)

        when: "a registration with a short timeout comes in meanwhile"
        Operation quick = new Operation()
        quick.register(sweeper, Duration.ofMillis(5))

        and: "the first registration starts the sweeper with its own tick"
        sweeper.start(TimeoutSweeper.tick(Duration.ofSeconds(10).toNanos()))

        then:
        sweeper.tickNanos() == TimeUnit.MILLISECONDS.toNanos(2) || quick.entry.timedOut
        sweeper.nextSweepNanos() <= TimeUnit.MILLISECONDS.toNanos(2) || quick.entry.timedOut
        quick.result.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
    }

    void "an operation that registers as the sweeper stops keeps its tick when another operation restarts the sweeper"() {
        given: "a 200 ms operation registers while the idle sweeper is still running"
        sweeper.@running.set(true)
        Operation quick = new Operation()
        quick.register(sweeper, Duration.ofMillis(200))

        and: "the sweeper stops, as it does after its idle walk, resetting the tick"
        sweeper.@tick = TimeUnit.MILLISECONDS.toNanos(TimeoutSweeper.MAX_TICK_MILLIS)
        sweeper.@running.set(false)

        when: "a 10 s operation wins the restart"
        Operation slow = new Operation()
        slow.register(sweeper, Duration.ofSeconds(10))

        then: "the sweeper walks at once, and takes the tick that the 200 ms operation needs, unless that walk was late enough to time it out already"
        sweeper.nextSweepNanos() <= TimeUnit.MILLISECONDS.toNanos(20) || quick.entry.timedOut
        new PollingConditions(timeout: 5, delay: 0.005).eventually {
            assert sweeper.tickNanos() == TimeUnit.MILLISECONDS.toNanos(20) || quick.entry.timedOut
        }
        quick.result.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
        !slow.result.done
    }

    void "an operation that the sweeper ends twice, as closing and registering can, is completed and cancelled once"() {
        given:
        AtomicInteger dispatched = new AtomicInteger()
        TimeoutSweeper counting = new TimeoutSweeper(Duration.ofMillis(50), { Runnable task ->
            dispatched.incrementAndGet()
            task.run()
        } as Executor)
        Operation operation = new Operation()
        operation.register(counting, Duration.ofSeconds(30))

        when:
        counting.settle(operation.entry, TimeoutSweeper.Entry.SHUT_DOWN, "first")
        counting.settle(operation.entry, TimeoutSweeper.Entry.TIMED_OUT, "second")

        then:
        dispatched.get() == 1
        operation.result.get().errors[0].message == "first"
        operation.result.get().errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        operation.input.cancelled

        cleanup:
        counting.close()
    }

    void "operations registered while the sweeper closes are all ended and cancelled"() {
        given:
        int threads = 8
        int perThread = 2_000
        List<List<Operation>> operations = (0..<threads).collect { [] }
        CountDownLatch go = new CountDownLatch(1)

        when:
        List<Thread> registering = (0..<threads).collect { int t ->
            Thread.start {
                go.await()
                for (int i = 0; i < perThread; i++) {
                    Operation operation = new Operation()
                    operation.register(sweeper, Duration.ofSeconds(30))
                    operations[t].add(operation)
                }
            }
        }
        go.countDown()
        Thread.sleep(2)
        sweeper.close()
        registering*.join()
        List<Operation> all = operations.flatten() as List<Operation>

        then:
        all.size() == threads * perThread
        new PollingConditions(timeout: 10, delay: 0.1).eventually {
            assert all.every { it.result.done && it.input.cancelled }
        }
        all.every { it.result.get().errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE }
        all.every { !it.entry.holdsResult() }
    }

    void "tick relaxes back to MAX_TICK once a short-timeout operation finishes while a long-timeout operation remains active"() {
        given:
        Operation slow = new Operation()
        slow.register(sweeper, Duration.ofSeconds(10))

        when:
        Operation quick = new Operation()
        quick.register(sweeper, Duration.ofMillis(20))

        then:
        new PollingConditions(timeout: 5, delay: 0.005).eventually {
            assert quick.entry.timedOut
            assert sweeper.tickNanos() == TimeUnit.MILLISECONDS.toNanos(TimeoutSweeper.MAX_TICK_MILLIS)
        }
        !slow.result.done
    }

    void "an entry claimed by completion is not timed out by the sweeper"() {
        given:
        AtomicInteger dispatched = new AtomicInteger()
        TimeoutSweeper counting = new TimeoutSweeper(Duration.ofMillis(50), { Runnable task ->
            dispatched.incrementAndGet()
            task.run()
        } as Executor)
        Operation operation = new Operation()
        operation.register(counting, Duration.ofMillis(30))

        when:
        assert operation.entry.complete()
        operation.entry.done()
        counting.settle(operation.entry, TimeoutSweeper.Entry.TIMED_OUT, "late")

        then:
        dispatched.get() == 0
        !operation.result.done
        !operation.input.cancelled

        cleanup:
        counting.close()
    }

    /**
     * An operation as the executor registers it: its result lets go of the entry when it completes.
     */
    void "an operation that times out is completed even when the completer cannot start a thread: #failure"() {
        given:
        TimeoutSweeper failing = new TimeoutSweeper(Duration.ofMillis(50), { Runnable task -> throw error } as Executor)
        Operation slow = new Operation()

        when:
        slow.register(failing, Duration.ofMillis(20))

        then: "the sweeper's thread completes it"
        slow.result.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert slow.input.cancelled
        }

        cleanup:
        failing.close()

        where:
        failure            | error
        "OutOfMemoryError" | new OutOfMemoryError("unable to create native thread")
        "an exception"     | new IllegalStateException("no thread")
    }

    static class Operation {
        final CompletableFuture<ExecutionResult> result = new CompletableFuture<>()
        final ExecutionInput input = ExecutionInput.newExecutionInput().query("{ hello }").build()
        volatile TimeoutSweeper.Entry entry
        /**
         * Whether the operation's own completion won over the sweeper.
         */
        volatile boolean won

        void register(TimeoutSweeper sweeper, Duration timeout) {
            TimeoutSweeper.Entry registered = sweeper.register(result, input, timeout)
            entry = registered
            result.whenComplete { r, e -> registered.done() }
        }

        /**
         * Completes the result as the executor does, unless the sweeper has claimed it.
         */
        boolean complete(ExecutionResult answer) {
            return entry.complete() && result.complete(answer)
        }
    }
}
