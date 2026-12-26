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
import graphql.GraphQLError
import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Requires
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import jakarta.inject.Singleton
import org.dataloader.DataLoaderRegistry
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Specification
import java.util.concurrent.atomic.AtomicInteger
import spock.util.concurrent.PollingConditions
import java.util.concurrent.ExecutorService
import jakarta.inject.Named
import io.micronaut.scheduling.TaskExecutors

import java.lang.ref.WeakReference
import java.time.Duration
import java.util.Queue
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Checks how {@code graphql.execution.timeout} times out operations through the
 * {@link TimeoutSweeper} of the executor.
 */
class ExecutionTimeoutSpec extends Specification {

    static final AtomicReference<ExecutionInput> LAST_INPUT = new AtomicReference<>()
    static final List<ExecutionInput> INPUTS = new CopyOnWriteArrayList<>()
    static final List<GraphQLRequestOutcome> OUTCOMES = new CopyOnWriteArrayList<>()
    // the request a customizer is given: one executed without it skips the customizer
    static final HttpRequest<?> HTTP_REQUEST = HttpRequest.POST("/graphql", "")
    static final List<ClosingRegistry> REGISTRIES = new CopyOnWriteArrayList<>()
    static final AtomicReference<CompletableFuture<String>> CONTROLLED = new AtomicReference<>()
    static final AtomicReference<CompletableFuture<ExecutionInput>> CUSTOMIZING = new AtomicReference<>()
    static final AtomicReference<CountDownLatch> RESOLVING = new AtomicReference<>()
    static final AtomicReference<CountDownLatch> RESOLVED = new AtomicReference<>()
    static final AtomicReference<CountDownLatch> RELEASING = new AtomicReference<>()
    static final AtomicReference<CountDownLatch> RELEASED = new AtomicReference<>()
    static final AtomicInteger RECORDED = new AtomicInteger()
    static final AtomicReference<CountDownLatch> HOLDING = new AtomicReference<>()
    static final AtomicReference<CountDownLatch> HELD = new AtomicReference<>()

    @AutoCleanup
    ApplicationContext context

    def setup() {
        LAST_INPUT.set(null)
        INPUTS.clear()
        OUTCOMES.clear()
        CONTROLLED.set(null)
        CUSTOMIZING.set(null)
        RESOLVING.set(new CountDownLatch(1))
        RESOLVED.set(new CountDownLatch(1))
        RELEASING.set(new CountDownLatch(1))
        RELEASED.set(new CountDownLatch(1))
        REGISTRIES.clear()
        RECORDED.set(0)
        HOLDING.set(new CountDownLatch(1))
        HELD.set(new CountDownLatch(1))
    }

    void "a slow operation times out within the timeout and one tick, is cancelled and releases its registry"() {
        given:
        start("200ms", [("spec.customizer"): "capture", ("spec.registry"): "prototype"])
        long tick = TimeUnit.NANOSECONDS.toMillis(TimeoutSweeper.tick(Duration.ofMillis(200).toNanos()))

        when:
        long started = System.nanoTime()
        ExecutionResult result = execute("{ pending }")
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        then:
        tick == 20
        result.errors[0].errorType == GraphQLErrorType.TIMEOUT
        result.errors[0].message == "The operation did not complete within PT0.2S"
        elapsed >= 200
        // the margin is for a busy build machine
        elapsed < 200 + tick + 500

        and: "the execution is cancelled and its registry released, after the result completes"
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert LAST_INPUT.get().cancelled
            assert REGISTRIES.size() == 1
            assert REGISTRIES[0].closed
        }
    }

    void "a timeout longer than nanoseconds can hold does not fail the operation"() {
        given:
        start("146000d", [:])
        CompletableFuture<String> fetched = new CompletableFuture<>()
        CONTROLLED.set(fetched)

        when:
        CompletableFuture<ExecutionResult> stage = executor().execute(GraphQLRequest.builder("{ controlled }").build()).toCompletableFuture()
        Thread.sleep(200)

        then:
        !stage.done

        when:
        fetched.complete("fetched")

        then:
        stage.get(5, TimeUnit.SECONDS).data == [controlled: "fetched"]
    }

    void "an operation whose exception resolver is still running at its deadline is timed out"() {
        given:
        start("200ms", [("spec.resolver"): "blocking"])

        CompletableFuture<String> fetched = new CompletableFuture<>()
        CONTROLLED.set(fetched)

        when: "the fetch fails on another thread once the operation is running, and its resolver blocks past the deadline"
        long started = System.nanoTime()
        CompletableFuture<ExecutionResult> stage = executor().execute(GraphQLRequest.builder("{ controlled }").build()).toCompletableFuture()
        Thread.start { fetched.completeExceptionally(new IllegalStateException("The fetch failed")) }
        assert RESOLVING.get().await(5, TimeUnit.SECONDS)
        ExecutionResult result = stage.get(5, TimeUnit.SECONDS)
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        then: "the operation times out while the resolver still blocks"
        RESOLVED.get().count == 1
        result.errors[0].errorType == GraphQLErrorType.TIMEOUT
        elapsed < 200 + 20 + 500

        cleanup:
        RESOLVED.get().countDown()
    }

    void "a fast operation is not timed out, and its entry lets go of its result while a slower one is in flight"() {
        given:
        start("30s")
        // in flight for the whole feature, before the fast one in the sweeper's list
        CompletableFuture<ExecutionResult> pending = executor().execute(GraphQLRequest.builder("{ pending }").build()).toCompletableFuture()

        when:
        List<WeakReference<Object>> fast = executeFast()

        then:
        new PollingConditions(timeout: 10, delay: 0.1).eventually {
            System.gc()
            assert fast.every { it.get() == null }
        }
        !pending.done
    }

    void "an operation that completes lets go of its result in its entry at once, before the sweeper drops the entry"() {
        given:
        start("30s")
        CompletableFuture<String> fetched = new CompletableFuture<>()
        CONTROLLED.set(fetched)
        CompletableFuture<ExecutionResult> stage = executor().execute(GraphQLRequest.builder("{ controlled }").build()).toCompletableFuture()
        TimeoutSweeper.Entry entry = executor().timeoutSweeper().@tail.get()

        expect:
        !stage.done
        entry.holdsResult()

        when: "the operation, started on a thread of its own, waits for the fetch, which completes on this thread"
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert fetched.numberOfDependents > 0
        }
        fetched.complete("done")

        then:
        stage.done
        stage.get().data == [controlled: "done"]
        !entry.holdsResult()
    }

    void "the sweeper stops when no operation has run for a while, and starts again"() {
        given:
        start("200ms")

        when:
        execute("{ hello }")
        TimeoutSweeper sweeper = executor().timeoutSweeper()

        then: "the sweeper stops after it has been idle for a while, and its thread ends"
        new PollingConditions(timeout: 10, delay: 0.1).eventually {
            assert !sweeper.running
            assert !sweeper.hasThread()
        }

        when:
        ExecutionResult result = execute("{ pending }")

        then: "the next operation starts it again"
        result.errors[0].errorType == GraphQLErrorType.TIMEOUT
        executor().timeoutSweeper().is(sweeper)
        new PollingConditions(timeout: 10, delay: 0.1).eventually {
            assert !sweeper.running
        }
    }

    void "closing the context stops the sweeper, and ends the operations in flight, releasing their registries"() {
        given:
        start("30s", [("spec.customizer"): "capture", ("spec.registry"): "prototype"])
        DefaultGraphQLExecutor executor = executor()
        // a fetcher whose stage never completes keeps the operation in flight
        CompletableFuture<ExecutionResult> pending = executor.execute(GraphQLRequest.builder("{ pending }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()
        TimeoutSweeper sweeper = executor.timeoutSweeper()

        expect: "the request, which runs on a thread of its own, has its registry"
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert REGISTRIES.size() == 1
        }
        sweeper.running
        sweeper.hasThread()
        !pending.done
        !REGISTRIES[0].closed

        when:
        context.close()

        then:
        new PollingConditions(timeout: 10, delay: 0.1).eventually {
            assert sweeper.terminated
            assert pending.done
            assert LAST_INPUT.get().cancelled
            assert REGISTRIES[0].closed
        }
        !sweeper.running
        executor.timeoutSweeper() == null
        pending.get().errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        pending.get().errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
    }

    void "closing the executor does not report the operations it ends as timeouts to request observers"() {
        given:
        start("30s", [("spec.observer"): "recording"])
        DefaultGraphQLExecutor executor = executor()
        CompletableFuture<ExecutionResult> pending = executor.execute(GraphQLRequest.builder("{ pending }").build()).toCompletableFuture()

        when:
        executor.close()

        then: "the operation is ended with an error of its own, which observers record as cancelled"
        pending.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert OUTCOMES == [GraphQLRequestOutcome.CANCELLED]
        }

        when: "an operation that reaches the closed executor"
        ExecutionResult late = executor.execute(GraphQLRequest.builder("{ hello }").build()).toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        late.errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        late.errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert OUTCOMES == [GraphQLRequestOutcome.CANCELLED, GraphQLRequestOutcome.CANCELLED]
        }
    }

    void "an operation that times out is reported as a timeout to request observers"() {
        given:
        start("100ms", [("spec.observer"): "recording"])

        when:
        ExecutionResult result = execute("{ pending }")

        then:
        result.errors[0].errorType == GraphQLErrorType.TIMEOUT
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert OUTCOMES == [GraphQLRequestOutcome.TIMEOUT]
        }
    }

    void "an operation whose input customizer resumes after the context closed is ended, not started, and releases its registry"() {
        given:
        start("30s", [("spec.customizer"): "pending", ("spec.registry"): "prototype"])
        DefaultGraphQLExecutor executor = executor()
        CompletableFuture<ExecutionResult> stage = executor.execute(GraphQLRequest.builder("{ pending }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()

        expect: "the customizer has the input, and has not resumed"
        new PollingConditions(timeout: 30, delay: 0.01).eventually {
            assert CUSTOMIZING.get() != null
        }
        LAST_INPUT.get() != null
        !stage.done

        when:
        context.close()
        CUSTOMIZING.get().complete(LAST_INPUT.get())

        then: "the result completes before the input is cancelled, on the thread that ends the operation"
        ExecutionResult result = stage.get(30, TimeUnit.SECONDS)
        result.errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        result.errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
        new PollingConditions(timeout: 30, delay: 0.01).eventually {
            assert LAST_INPUT.get().cancelled
            assert REGISTRIES.size() == 1
            assert REGISTRIES[0].closed
        }
    }

    void "an operation that registers as the executor closes is not started, though its completion has yet to run"() {
        given: "a sweeper that closed once the executor handed it out, whose completer and stopper hold their tasks, and threads that start when told"
        start("30s", [("spec.customizer"): "capture"])
        DefaultGraphQLExecutor executor = executor()
        Queue<Runnable> completions = new ConcurrentLinkedQueue<>()
        Queue<Runnable> starts = new ConcurrentLinkedQueue<>()
        TimeoutSweeper sweeper = holding(completions)
        sweeper.close()
        executor.startWith({ Runnable task -> starts.add(task) } as Executor, sweeper)

        when:
        CompletableFuture<ExecutionResult> stage = executor.execute(GraphQLRequest.builder("{ hello }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()

        then: "closing claimed it as it registered, and its completion waits for the completer"
        completions.size() == 1
        !stage.done

        when: "whatever it started runs"
        runAll(starts)

        then: "neither the interceptors nor the customizer ran"
        LAST_INPUT.get() == null

        when:
        runAll(completions)

        then:
        stage.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        LAST_INPUT.get() == null
    }

    void "an operation that the sweeper claims before its thread starts is not started"() {
        given: "a sweeper whose completer and stopper hold their tasks, and threads that start when told"
        start("100ms", [("spec.customizer"): "capture"])
        DefaultGraphQLExecutor executor = executor()
        Queue<Runnable> completions = new ConcurrentLinkedQueue<>()
        Queue<Runnable> starts = new ConcurrentLinkedQueue<>()
        executor.startWith({ Runnable task -> starts.add(task) } as Executor, holding(completions))

        when:
        CompletableFuture<ExecutionResult> stage = executor.execute(GraphQLRequest.builder("{ hello }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()

        then: "its thread waits to start, and the sweeper claims it at its deadline, handing its completion to the completer"
        starts.size() == 1
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert completions.size() == 1
        }
        !stage.done

        when: "its thread starts"
        runAll(starts)

        then: "neither the interceptors nor the customizer ran"
        LAST_INPUT.get() == null

        when:
        runAll(completions)

        then:
        stage.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
        LAST_INPUT.get() == null
    }

    void "an operation that the sweeper claims while its customizer runs is not started on the thread that resumes it"() {
        given: "a sweeper whose completer and stopper hold their tasks, threads that start when told, and a customizer that resumes when told"
        start("500ms", [("spec.customizer"): "pending"])
        DefaultGraphQLExecutor executor = executor()
        Queue<Runnable> completions = new ConcurrentLinkedQueue<>()
        Queue<Runnable> starts = new ConcurrentLinkedQueue<>()
        executor.startWith({ Runnable task -> starts.add(task) } as Executor, holding(completions))

        when: "its first thread runs the interceptors and the customizer, which does not resume"
        CompletableFuture<ExecutionResult> stage = executor.execute(GraphQLRequest.builder("mutation { record }").httpRequest(HTTP_REQUEST).build())
                .toCompletableFuture()
        runAll(starts)

        then: "the sweeper claims it at its deadline, and hands its completion to the completer"
        CUSTOMIZING.get() != null
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert completions.size() == 1
        }
        !stage.done

        when: "the customizer resumes on a thread of its own, which hands the execution to another of the request's threads"
        CUSTOMIZING.get().complete(LAST_INPUT.get())
        runAll(starts)

        then: "the mutation is not executed"
        RECORDED.get() == 0

        when:
        runAll(completions)

        then:
        stage.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
        RECORDED.get() == 0
    }

    void "an operation times out while its resolver holds the only worker of the blocking executor in a call that an interrupt does not end"() {
        given:
        start("200ms", ["micronaut.executors.blocking.type": "fixed", "micronaut.executors.blocking.number-of-threads": 1])

        when:
        CompletableFuture<ExecutionResult> stage = executor().execute(GraphQLRequest.builder("{ held }").build()).toCompletableFuture()

        then: "the timeout arrives, though the resolver still holds the worker"
        HOLDING.get().await(5, TimeUnit.SECONDS)
        stage.get(5, TimeUnit.SECONDS).errors[0].errorType == GraphQLErrorType.TIMEOUT
        HELD.get().count == 1

        cleanup:
        HELD.get().countDown()
    }

    void "without a timeout the executor has no sweeper"() {
        given:
        context = ApplicationContext.run(["spec.name": ExecutionTimeoutSpec.simpleName])

        when:
        execute("{ hello }")

        then:
        executor().@timeoutSweeper == null
    }

    void "an operation without a timeout pays nothing for the sweeper: it is not tracked, and closing the executor leaves it to complete"() {
        given:
        context = ApplicationContext.run(["spec.name": ExecutionTimeoutSpec.simpleName])
        DefaultGraphQLExecutor executor = executor()
        CompletableFuture<String> fetched = new CompletableFuture<>()
        CONTROLLED.set(fetched)
        CompletableFuture<ExecutionResult> stage = executor.execute(GraphQLRequest.builder("{ controlled }").build()).toCompletableFuture()
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert fetched.numberOfDependents > 0
        }

        when: "the executor closes while the operation is in flight"
        executor.close()
        Thread.sleep(200)

        then: "no sweeper was created, and nothing ended the operation"
        executor.@timeoutSweeper == null
        !stage.done

        when:
        fetched.complete("done")

        then: "it completes with its own result"
        stage.get(5, TimeUnit.SECONDS).data == [controlled: "done"]
    }

    void "closing the executor ends and cancels active operations, and releases their registries"() {
        given:
        start("30s", [("spec.customizer"): "capture", ("spec.registry"): "prototype"])
        CompletableFuture<ExecutionResult> pending = executor().execute(GraphQLRequest.builder("{ pending }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()

        expect:
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert LAST_INPUT.get() != null
            assert REGISTRIES.size() == 1
        }
        !pending.done

        when: "the executor closes, though the fetcher never completes its stage"
        executor().close()

        then:
        ExecutionResult result = pending.get(5, TimeUnit.SECONDS)
        result.errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        result.errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
        // the result completes before the input is cancelled, on the thread that ends the operation
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert LAST_INPUT.get().cancelled
            assert REGISTRIES[0].closed
        }
    }

    void "closing the executor ends an operation whose exception resolver still blocks"() {
        given:
        start("30s", [("spec.resolver"): "blocking"])
        CompletableFuture<String> fetched = new CompletableFuture<>()
        CONTROLLED.set(fetched)
        CompletableFuture<ExecutionResult> stage = executor().execute(GraphQLRequest.builder("{ controlled }").build()).toCompletableFuture()

        when: "the fetch fails, its resolver blocks, and the executor closes meanwhile"
        Thread.start { fetched.completeExceptionally(new IllegalStateException("The fetch failed")) }
        assert RESOLVING.get().await(5, TimeUnit.SECONDS)
        executor().close()

        then: "the caller's result is settled with the shutdown error while the resolver still waits"
        ExecutionResult result = stage.get(5, TimeUnit.SECONDS)
        RESOLVED.get().count == 1
        result.errors[0].errorType == GraphQLErrorType.UNAVAILABLE
        result.errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE

        cleanup:
        RESOLVED.get().countDown()
    }

    void "closing the executor ends operations whose callbacks wait for each other's result"() {
        given:
        start("30s")
        CompletableFuture<ExecutionResult> first = executor().execute(GraphQLRequest.builder("{ pending }").build()).toCompletableFuture()
        CompletableFuture<ExecutionResult> second = executor().execute(GraphQLRequest.builder("{ pending }").build()).toCompletableFuture()
        // each callback waits for the other operation's result, which the executor ends too
        first.whenComplete { r, e -> second.get(10, TimeUnit.SECONDS) }
        second.whenComplete { r, e -> first.get(10, TimeUnit.SECONDS) }

        when:
        long started = System.nanoTime()
        Thread closing = Thread.start { executor().close() }
        closing.join(5000)
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        then: "closing returns at once, and both results are ended"
        !closing.alive
        elapsed < 3000
        first.get(1, TimeUnit.SECONDS).errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
        second.get(1, TimeUnit.SECONDS).errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
    }

    void "closing the executor ends and cancels every operation, though a thread to end one cannot be started"() {
        given:
        start("30s", [("spec.customizer"): "capture"])
        DefaultGraphQLExecutor executor = executor()
        CompletableFuture<ExecutionResult> first = executor.execute(GraphQLRequest.builder("{ pending }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()
        CompletableFuture<ExecutionResult> second = executor.execute(GraphQLRequest.builder("{ pending }").httpRequest(HTTP_REQUEST).build()).toCompletableFuture()
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert INPUTS.size() == 2
        }
        List<ExecutionInput> inputs = new ArrayList<>(INPUTS)
        def starts = new AtomicInteger()
        // the first thread cannot be created, as when the native threads are exhausted
        executor.timeoutSweeper().shutdownCompleter = { Runnable task ->
            if (starts.getAndIncrement() == 0) {
                throw new OutOfMemoryError("unable to create native thread")
            }
            Thread.ofVirtual().start(task)
        } as java.util.concurrent.Executor

        when:
        Thread closing = Thread.start { executor.close() }
        closing.join(5000)

        then: "closing returns, both results are ended, and both operations are cancelled"
        !closing.alive
        starts.get() == 2
        first.get(1, TimeUnit.SECONDS).errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
        second.get(1, TimeUnit.SECONDS).errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE
        new PollingConditions(timeout: 5, delay: 0.01).eventually {
            assert inputs.every { it.cancelled }
        }
    }

    void "operations that reach the executor while it closes are all ended, and release the registries of those that started"() {
        given:
        start("30s", [("spec.registry"): "prototype"])
        DefaultGraphQLExecutor executor = executor()
        int threads = 4
        int perThread = 200
        List<CompletableFuture<ExecutionResult>> stages = new CopyOnWriteArrayList<>()
        List<Throwable> failures = new CopyOnWriteArrayList<>()
        CountDownLatch go = new CountDownLatch(1)
        CountDownLatch halfway = new CountDownLatch(threads)

        when: "the executor closes while threads keep sending operations whose fetchers never complete"
        List<Thread> sending = (0..<threads).collect {
            Thread.start {
                try {
                    go.await()
                    for (int i = 0; i < perThread; i++) {
                        stages.add(executor.execute(GraphQLRequest.builder("{ pending }").build()).toCompletableFuture())
                        if (i == perThread / 2) {
                            halfway.countDown()
                        }
                    }
                } catch (Throwable e) {
                    failures.add(e)
                }
            }
        }
        go.countDown()
        assert halfway.await(10, TimeUnit.SECONDS)
        executor.close()
        sending*.join()

        then: "every one is ended with the shutdown error, and those that started release their registries"
        failures.empty
        stages.size() == threads * perThread
        new PollingConditions(timeout: 10, delay: 0.05).eventually {
            assert stages.every { it.done }
            assert REGISTRIES.every { it.closed }
        }
        stages.every { it.get().errors[0].message == TimeoutSweeper.SHUTDOWN_MESSAGE }
    }

    void "an operation whose registry blocks while it is released is still timed out at its deadline"() {
        given:
        start("200ms", [("spec.registry"): "blocking"])
        CompletableFuture<String> fetched = new CompletableFuture<>()
        CONTROLLED.set(fetched)

        when: "the fetch completes on another thread, which then releases the registry, whose destruction blocks"
        long started = System.nanoTime()
        CompletableFuture<ExecutionResult> stage = executor().execute(GraphQLRequest.builder("{ controlled }").build()).toCompletableFuture()
        Thread.start { fetched.complete("done") }
        assert RELEASING.get().await(5, TimeUnit.SECONDS)
        ExecutionResult result = stage.get(5, TimeUnit.SECONDS)
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        then: "the operation times out while the registry's destruction still blocks"
        RELEASED.get().count == 1
        result.errors[0].errorType == GraphQLErrorType.TIMEOUT
        elapsed < 200 + 20 + 500

        cleanup:
        RELEASED.get().countDown()
    }

    /**
     * Runs a fast operation in a method of its own, so that no local variable holds its result.
     *
     * @return weak references to its result and to the stage that completed with it
     */
    private List<WeakReference<Object>> executeFast() {
        CompletableFuture<ExecutionResult> stage = executor().execute(GraphQLRequest.builder("{ hello }").build()).toCompletableFuture()
        ExecutionResult result = stage.get(5, TimeUnit.SECONDS)
        assert result.errors.empty
        assert result.data == [hello: "world"]
        return [new WeakReference<Object>(stage), new WeakReference<Object>(result)]
    }

    private void start(String timeout, Map<String, Object> properties = [:]) {
        context = ApplicationContext.run(["spec.name": ExecutionTimeoutSpec.simpleName, "graphql.execution.timeout": timeout] + properties)
    }

    /**
     * @return a sweeper whose completer holds its tasks, and that stops no operation itself, so
     * that only what the test runs stops one
     */
    private static TimeoutSweeper holding(Queue<Runnable> completions) {
        return new TimeoutSweeper(Duration.ofSeconds(1), { Runnable task -> completions.add(task) } as Executor,
                Duration.ofSeconds(5), { Runnable task -> } as Executor)
    }

    private static void runAll(Queue<Runnable> tasks) {
        Runnable task
        while ((task = tasks.poll()) != null) {
            task.run()
        }
    }

    private DefaultGraphQLExecutor executor() {
        return context.getBean(GraphQLExecutor) as DefaultGraphQLExecutor
    }

    private ExecutionResult execute(String document) {
        return executor().execute(GraphQLRequest.builder(document).httpRequest(HTTP_REQUEST).build()).toCompletableFuture().get(5, TimeUnit.SECONDS)
    }

    static class ClosingRegistry extends DataLoaderRegistry {
        volatile boolean closed

        void close() {
            closed = true
        }
    }

    static class BlockingRegistry extends DataLoaderRegistry {
        void close() {
            RELEASING.get().countDown()
            RELEASED.get().await(30, TimeUnit.SECONDS)
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "ExecutionTimeoutSpec")
    static class TimeoutFactory {

        @Bean
        @Singleton
        GraphQL graphQL(@Named(TaskExecutors.BLOCKING) ExecutorService blocking) {
            def registry = new SchemaParser().parse("type Query { hello: String, pending: String, controlled: String, held: String }"
                    + " type Mutation { record: String }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            .dataFetcher("pending", { new CompletableFuture<String>() } as DataFetcher)
                            .dataFetcher("controlled", { CONTROLLED.get() } as DataFetcher)
                            // holds a worker of the blocking executor in a call that an interrupt does not end
                            .dataFetcher("held", { CompletableFuture.supplyAsync({
                                HOLDING.get().countDown()
                                boolean released = false
                                while (!released) {
                                    try {
                                        released = HELD.get().await(30, TimeUnit.SECONDS) || true
                                    } catch (InterruptedException ignored) {
                                        // the call goes on
                                    }
                                }
                                return "late"
                            }, blocking) } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                            .dataFetcher("record", { RECORDED.incrementAndGet(); "recorded" } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }

        @Prototype
        @Bean(preDestroy = "close")
        @Requires(property = "spec.registry", value = "prototype")
        ClosingRegistry registry() {
            def registry = new ClosingRegistry()
            REGISTRIES.add(registry)
            return registry
        }

        @Prototype
        @Bean(preDestroy = "close")
        @Requires(property = "spec.registry", value = "blocking")
        BlockingRegistry blockingRegistry() {
            return new BlockingRegistry()
        }
    }

    @Singleton
    @Requires(property = "spec.resolver", value = "blocking")
    static class BlockingResolver implements GraphQLExceptionResolver {
        @Override
        GraphQLError resolve(Throwable exception, GraphQLError error) {
            RESOLVING.get().countDown()
            RESOLVED.get().await(30, TimeUnit.SECONDS)
            return error
        }
    }

    @Singleton
    @Requires(property = "spec.observer", value = "recording")
    static class RecordingObserver implements GraphQLRequestObserver {
        @Override
        GraphQLRequestObserver.Observation observe(GraphQLRequest request) {
            return { GraphQLRequestOutcome outcome, ExecutionResult result, Throwable error -> OUTCOMES.add(outcome) } as GraphQLRequestObserver.Observation
        }
    }

    @Singleton
    @Requires(property = "spec.customizer", value = "pending")
    static class PendingCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            LAST_INPUT.set(executionInput)
            CompletableFuture<ExecutionInput> resumed = new CompletableFuture<>()
            CUSTOMIZING.set(resumed)
            return Mono.fromFuture(resumed)
        }
    }

    @Singleton
    @Requires(property = "spec.customizer", value = "capture")
    static class CapturingCustomizer implements GraphQLExecutionInputCustomizer {
        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            LAST_INPUT.set(executionInput)
            INPUTS.add(executionInput)
            return Mono.just(executionInput)
        }
    }
}
