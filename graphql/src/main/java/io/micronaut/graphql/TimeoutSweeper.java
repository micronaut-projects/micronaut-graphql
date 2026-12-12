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
package io.micronaut.graphql;

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Times out the operations of a {@link DefaultGraphQLExecutor}, with a cost per operation of a
 * few uncontended memory operations and no thread wake-up.
 *
 * <p>Each operation adds an entry to a linked list that one sweeper thread owns: an atomic swap of
 * the tail and a store that links it, as in a multi-producer, single-consumer queue. An operation
 * that completes clears its entry's references, so that a finished entry holds no result. The
 * sweeper wakes up once a tick, a tenth of the timeout, at most {@value #MAX_TICK_MILLIS} ms and at
 * least {@value #MIN_TICK_MILLIS} ms, walks the list, unlinks the entries of finished operations
 * and times out those past their deadline. A timeout therefore fires up to one tick late.</p>
 *
 * <p>Unlike a queue that only drops entries from its head as their deadlines pass, which would hold
 * an entry for every operation of the last timeout (900,000 entries at 30,000 operations a second
 * and a 30 s timeout), the list holds only the operations in flight and those that started in the
 * last tick, so that its entries die young. The sweeper's work per tick is proportional to that,
 * and the order of the deadlines does not matter.</p>
 *
 * <p>The sweeper stops when the list has been empty for a while, so that an idle application
 * has no ticking thread, and its thread ends soon after; the first operation after that starts it
 * again. {@link #close()} stops it for good.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
final class TimeoutSweeper implements AutoCloseable {

    static final long MAX_TICK_MILLIS = 50;
    static final long MIN_TICK_MILLIS = 2;
    /**
     * How long the sweeper keeps ticking once the list is empty, before it stops.
     */
    static final Duration DEFAULT_LINGER = Duration.ofSeconds(1);

    private static final Logger LOG = LoggerFactory.getLogger(TimeoutSweeper.class);
    private static final long MAX_TICK = TimeUnit.MILLISECONDS.toNanos(MAX_TICK_MILLIS);
    private static final long MIN_TICK = TimeUnit.MILLISECONDS.toNanos(MIN_TICK_MILLIS);
    /**
     * The longest timeout kept exactly, so that deadlines never overflow (about 73 years).
     */
    private static final long MAX_TIMEOUT = Long.MAX_VALUE / 4;
    private static final AtomicInteger THREADS = new AtomicInteger();

    private final long linger;
    private final ScheduledThreadPoolExecutor scheduler;
    private final Runnable sweep = this::sweep;
    /**
     * The last entry, where operations add theirs.
     */
    private final AtomicReference<Entry> tail;
    /**
     * Whether a sweep is scheduled or running.
     */
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile boolean closed;
    private volatile long tick = MAX_TICK;
    /**
     * An entry that is no longer in the list and before its first entry. Only the sweeper reads
     * and writes it, and the {@code next} links of the entries after it.
     */
    private Entry head;
    /**
     * When the sweeper last found an entry, on the sweeper's clock.
     */
    private long lastActive;

    TimeoutSweeper() {
        this(DEFAULT_LINGER);
    }

    /**
     * @param linger how long the sweeper keeps ticking once the list is empty
     */
    TimeoutSweeper(Duration linger) {
        this.linger = linger.toNanos();
        Entry stub = new Entry();
        this.head = stub;
        this.tail = new AtomicReference<>(stub);
        String name = "graphql-timeouts-" + THREADS.incrementAndGet();
        this.scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, name);
            // never keeps the JVM alive, even for an executor outside an application context
            thread.setDaemon(true);
            return thread;
        });
        // the thread ends when the sweeper has stopped
        scheduler.setKeepAliveTime(Math.max(this.linger, TimeUnit.SECONDS.toNanos(1)), TimeUnit.NANOSECONDS);
        scheduler.allowCoreThreadTimeOut(true);
    }

    /**
     * Times out an operation unless it completes within the timeout. The caller calls
     * {@link Entry#done()} when the result completes.
     *
     * @param result  the result of the operation, which the timeout completes with an error
     *                classified {@link GraphQLErrorType#TIMEOUT}
     * @param input   the input of the operation, which the timeout cancels
     * @param timeout the timeout
     * @return the entry of the operation
     */
    Entry register(CompletableFuture<ExecutionResult> result, ExecutionInput input, Duration timeout) {
        long nanos = nanos(timeout);
        Entry entry = new Entry(System.nanoTime() + nanos, timeout, result, input);
        Entry previous = tail.getAndSet(entry);
        // links the entry for the sweeper, which may see the tail before the link; a release
        // store, so that the sweeper sees the entry's fields, without a full fence
        Entry.NEXT.setRelease(previous, entry);
        if (!running.get() && running.compareAndSet(false, true)) {
            start(nanos);
        }
        return entry;
    }

    /**
     * @return whether the sweeper is ticking
     */
    boolean isRunning() {
        return running.get() && !closed;
    }

    /**
     * @return whether the sweeper's thread has ended for good
     */
    boolean isTerminated() {
        return scheduler.isTerminated();
    }

    /**
     * @return whether the sweeper has a thread, ticking or waiting for work
     */
    boolean hasThread() {
        return scheduler.getPoolSize() > 0;
    }

    @Override
    public void close() {
        closed = true;
        scheduler.shutdownNow();
    }

    /**
     * @return the tick of a timeout: a tenth of it, within the bounds
     */
    static long tick(long timeoutNanos) {
        return Math.max(MIN_TICK, Math.min(timeoutNanos / 10, MAX_TICK));
    }

    private static long nanos(Duration timeout) {
        if (timeout.compareTo(Duration.ofNanos(MAX_TIMEOUT)) > 0) {
            return MAX_TIMEOUT;
        }
        // a negative timeout is past, as it was with CompletableFuture.completeOnTimeout
        return Math.max(timeout.toNanos(), -MAX_TIMEOUT);
    }

    private void start(long timeoutNanos) {
        if (closed) {
            return;
        }
        tick = tick(timeoutNanos);
        schedule();
    }

    private void schedule() {
        try {
            scheduler.schedule(sweep, tick, TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            // closed: the operations of a closed application context are not timed out
        }
    }

    private void sweep() {
        if (closed) {
            return;
        }
        long now = System.nanoTime();
        boolean active = true;
        try {
            active = sweep(now) || tail.get() != head;
        } finally {
            // the sweeper keeps ticking whatever happens to one walk
            if (active) {
                lastActive = now;
                schedule();
            } else if (now - lastActive < linger) {
                schedule();
            } else {
                running.set(false);
                // an operation that added an entry after the walk either saw the sweeper
                // running, or starts it, or the sweeper sees its entry here
                if (tail.get() != head && running.compareAndSet(false, true)) {
                    schedule();
                }
            }
        }
    }

    /**
     * Walks the list once: unlinks the entries of finished operations and times out those past
     * their deadline.
     *
     * @return whether the list had any entry
     */
    private boolean sweep(long now) {
        Entry previous = head;
        Entry entry = previous.next();
        boolean any = entry != null;
        while (entry != null) {
            Entry next = entry.next();
            if (!entry.expire(now)) {
                previous = entry;
            } else if (previous == head) {
                // the first entry becomes the head, as a queue's poll does
                head = entry;
                previous = entry;
            } else if (next != null) {
                // only the sweeper reads the links of entries that have a next one
                previous.next = next;
            } else {
                // the last entry, which an operation that is being added may link to, goes later
                previous = entry;
            }
            entry = next;
        }
        return any;
    }

    /**
     * The entry of an operation in the sweeper's list.
     */
    static final class Entry {

        private static final VarHandle NEXT;

        static {
            try {
                NEXT = MethodHandles.lookup().findVarHandle(Entry.class, "next", Entry.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private @Nullable Entry next;
        private final long deadline;
        private final @Nullable Duration timeout;
        private @Nullable CompletableFuture<ExecutionResult> result;
        private @Nullable ExecutionInput input;

        private Entry() {
            this(0, null, null, null);
        }

        private Entry(long deadline, @Nullable Duration timeout, @Nullable CompletableFuture<ExecutionResult> result,
                      @Nullable ExecutionInput input) {
            this.deadline = deadline;
            this.timeout = timeout;
            this.result = result;
            this.input = input;
        }

        /**
         * @return the next entry, as its operation linked it
         */
        private @Nullable Entry next() {
            return (Entry) NEXT.getAcquire(this);
        }

        /**
         * Lets go of the operation, whose result has completed.
         */
        void done() {
            result = null;
            input = null;
        }

        /**
         * @return whether the entry still holds the result of its operation
         */
        boolean holdsResult() {
            return result != null;
        }

        /**
         * Times out the operation if it is past its deadline. Run by the sweeper.
         *
         * @return whether the entry can leave the list: its operation is finished or timed out
         */
        private boolean expire(long now) {
            CompletableFuture<ExecutionResult> future = result;
            if (future == null) {
                return true;
            }
            if (future.isDone()) {
                done();
                return true;
            }
            if (now - deadline < 0) {
                return false;
            }
            // read before the result completes, which lets go of it
            ExecutionInput executionInput = input;
            try {
                if (future.complete(DefaultGraphQLExecutor.notExecuted(GraphQLErrorType.TIMEOUT,
                        "The operation did not complete within " + timeout)) && executionInput != null) {
                    executionInput.cancel();
                }
            } catch (RuntimeException e) {
                LOG.error("An operation could not be timed out", e);
            }
            done();
            return true;
        }
    }
}
