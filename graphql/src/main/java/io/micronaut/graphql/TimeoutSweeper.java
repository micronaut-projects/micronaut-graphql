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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

/**
 * Times out the operations of a {@link DefaultGraphQLExecutor}, and in an instance of its own the
 * pending values of fields, with a cost per operation of a
 * few uncontended memory operations and no thread wake-up.
 *
 * <p>Each operation adds an entry to a linked list that one sweeper thread owns: an atomic swap of
 * the tail and a store that links it, as in a multi-producer, single-consumer queue. An operation
 * that completes clears its entry's references, so that a finished entry holds no result. The
 * sweeper wakes up once a tick, a tenth of the shortest timeout it has seen since it started, at
 * most {@value #MAX_TICK_MILLIS} ms and at least {@value #MIN_TICK_MILLIS} ms. It walks the list as
 * far as the tail it finds when it starts the walk, unlinks the entries of finished operations and
 * hands those past their deadline to an executor, which completes them with an error and cancels
 * them, so that what runs when an operation completes never holds up the sweeper. A timeout
 * therefore fires up to one tick late. The sweeper and the operation claim the outcome of the
 * operation through its entry, so that once the sweeper has claimed it the operation's own result
 * is dropped, and once the operation has claimed it the sweeper leaves it alone.</p>
 *
 * <p>Unlike a queue that only drops entries from its head as their deadlines pass, which would hold
 * an entry for every operation of the last timeout (900,000 entries at 30,000 operations a second
 * and a 30 s timeout), the list holds only the operations in flight and those that started in the
 * last tick, so that its entries die young. The sweeper's work per tick is proportional to that,
 * and the order of the deadlines does not matter.</p>
 *
 * <p>The sweeper stops when the list has been empty for a while, so that an idle application
 * has no ticking thread, and its thread ends soon after; the first operation after that starts it
 * again. {@link #close()} stops it for good, and ends the operations still in flight with an error
 * classified {@link GraphQLErrorType#UNAVAILABLE}, not as timeouts,
 * and cancels them.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@SuppressWarnings("java:S3077") // volatile publishes the references, and what they refer to is safe to share
final class TimeoutSweeper implements AutoCloseable {

    static final long MAX_TICK_MILLIS = 50;
    static final long MIN_TICK_MILLIS = 2;
    /**
     * How long the sweeper keeps ticking once the list is empty, before it stops.
     */
    static final Duration DEFAULT_LINGER = Duration.ofSeconds(1);
    /**
     * The message of the error that ends an operation still in flight when the sweeper closes.
     */
    static final String SHUTDOWN_MESSAGE = "The operation was stopped because the application is shutting down";
    /**
     * How long {@link #close()} waits for the sweeper to hand over the operations in flight.
     */
    static final Duration DEFAULT_CLOSE_WAIT = Duration.ofSeconds(1);

    private static final Logger LOG = LoggerFactory.getLogger(TimeoutSweeper.class);
    private static final long MAX_TICK = TimeUnit.MILLISECONDS.toNanos(MAX_TICK_MILLIS);
    private static final long MIN_TICK = TimeUnit.MILLISECONDS.toNanos(MIN_TICK_MILLIS);
    /**
     * The longest timeout kept exactly, so that deadlines never overflow (about 73 years).
     */
    private static final long MAX_TIMEOUT = Long.MAX_VALUE / 4;
    private static final Duration LONGEST = Duration.ofNanos(MAX_TIMEOUT);
    private static final Duration MOST_NEGATIVE = Duration.ofNanos(-MAX_TIMEOUT);
    private static final AtomicInteger THREADS = new AtomicInteger();
    private static final AtomicInteger COMPLETERS = new AtomicInteger();
    /**
     * Completes each operation that times out on a virtual thread of its own: apart from every
     * pool whose workers the operation's resolvers may hold, such as the only worker of a bounded
     * blocking pool that a resolver holds in a call that an interrupt does not end, behind which
     * the timeout would wait; and apart from the other timeouts, whose completion callbacks may
     * block.
     */
    private static final Executor DEFAULT_COMPLETER = task -> Thread.ofVirtual()
            .name("graphql-timeout-completer-" + COMPLETERS.incrementAndGet())
            .start(task);
    /**
     * Completes each operation that closing ends on a virtual thread of its own: its callbacks may
     * wait for another operation's result, many of them must not each need a native thread, and
     * the completer may already be shut down with the application.
     */
    private static final Executor SHUTDOWN_COMPLETER = task -> Thread.ofVirtual().name("graphql-shutdown-completer").start(task);
    /**
     * Stops each operation that times out, such as by interrupting a resolver that blocks, on a
     * virtual thread of its own: apart from the completer, whose workers may be the very ones that
     * the operation's resolvers hold, and apart from the sweeper, which what stopping runs, such
     * as the callbacks of the pending values that it cancels, must not hold up.
     */
    private static final Executor DEFAULT_STOPPER = task -> Thread.ofVirtual().name("graphql-timeout-stopper").start(task);

    /**
     * Completes the operations that time out. Not final for tests, which wait for it to have done so.
     */
    volatile Executor completer;

    /**
     * Completes the operations that closing ends, for tests.
     */
    volatile Executor shutdownCompleter = SHUTDOWN_COMPLETER;

    /**
     * Runs once the walk has read the tail it goes as far as, for tests.
     */
    volatile @Nullable Runnable afterSnapshot;

    /**
     * Gets the tick that each reschedule picks, in nanoseconds, for tests.
     */
    volatile @Nullable LongConsumer afterReschedule;

    private final long linger;
    private final long closeWait;
    private final Executor stopper;
    private final BiFunction<GraphQLErrorType, String, ExecutionResult> errorResult;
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
    /**
     * Guards {@link #scheduled}, so that only one sweep is ever scheduled.
     */
    private final Object lock = new Object();
    private volatile boolean closed;
    /**
     * Completes once the operations that closing handed to the shutdown completer are ended, set
     * by the drain.
     */
    private volatile @Nullable CompletableFuture<Void> ended;
    private volatile long tick = MAX_TICK;
    private long pendingTick = MAX_TICK;
    private @Nullable ScheduledFuture<?> scheduled;
    /**
     * An entry that is no longer in the list and before its first entry. Only the sweeper reads
     * and writes it, and the {@code next} links of the entries after it.
     */
    private Entry head;
    /**
     * When the sweeper last found an entry, on the sweeper's clock.
     */
    private long lastActive;
    /**
     * The shortest tick that the entries kept by the current walk need.
     */
    private long keptTick = MAX_TICK;
    /**
     * The tail that the current walk goes as far as.
     */
    private @Nullable Entry walkedTail;

    TimeoutSweeper() {
        this(DEFAULT_LINGER);
    }

    /**
     * @param linger how long the sweeper keeps ticking once the list is empty
     */
    TimeoutSweeper(Duration linger) {
        this(linger, defaultCompleter());
    }

    /**
     * @param linger    how long the sweeper keeps ticking once the list is empty
     * @param completer the executor that completes and cancels the operations that time out
     */
    TimeoutSweeper(Duration linger, Executor completer) {
        this(linger, completer, DEFAULT_CLOSE_WAIT);
    }

    /**
     * @param linger      how long the sweeper keeps ticking once the list is empty
     * @param completer   the executor that completes and cancels the operations that time out
     * @param errorResult builds the result for timed out and shut down operations
     */
    TimeoutSweeper(Duration linger, Executor completer, BiFunction<GraphQLErrorType, String, ExecutionResult> errorResult) {
        this(linger, completer, DEFAULT_CLOSE_WAIT, DEFAULT_STOPPER, errorResult);
    }

    /**
     * @param linger    how long the sweeper keeps ticking once the list is empty
     * @param completer the executor that completes and cancels the operations that time out
     * @param closeWait how long {@link #close()} waits for the sweeper to end the operations in flight
     */
    TimeoutSweeper(Duration linger, Executor completer, Duration closeWait) {
        this(linger, completer, closeWait, DEFAULT_STOPPER);
    }

    /**
     * @param linger    how long the sweeper keeps ticking once the list is empty
     * @param completer the executor that completes and cancels the operations that time out
     * @param closeWait how long {@link #close()} waits for the sweeper to end the operations in flight
     * @param stopper   the executor that stops the operations that time out, apart from the completer
     */
    TimeoutSweeper(Duration linger, Executor completer, Duration closeWait, Executor stopper) {
        this(linger, completer, closeWait, stopper, GraphQLErrorMapper::notExecuted);
    }

    /**
     * @param linger      how long the sweeper keeps ticking once the list is empty
     * @param completer   the executor that completes and cancels the operations that time out
     * @param closeWait   how long {@link #close()} waits for the sweeper to end the operations in flight
     * @param stopper     the executor that stops the operations that time out, apart from the completer
     * @param errorResult builds the result for timed out and shut down operations
     */
    @SuppressWarnings("java:S2637") // it does set the completer
    TimeoutSweeper(Duration linger, Executor completer, Duration closeWait, Executor stopper,
                   BiFunction<GraphQLErrorType, String, ExecutionResult> errorResult) {
        this.linger = linger.toNanos();
        this.closeWait = closeWait.toNanos();
        this.completer = completer;
        this.stopper = stopper;
        this.errorResult = errorResult;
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
        // a sweep rescheduled sooner leaves no cancelled task behind, and none runs after close
        scheduler.setRemoveOnCancelPolicy(true);
        scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    /**
     * @return the executor that completes and cancels the operations that time out: a virtual
     * thread for each, which no resolver can hold
     */
    static Executor defaultCompleter() {
        return DEFAULT_COMPLETER;
    }

    /**
     * @return the executor that ends each operation on a thread of its own as the application
     * shuts down
     */
    static Executor defaultShutdownCompleter() {
        return SHUTDOWN_COMPLETER;
    }

    /**
     * Times out an operation unless it completes within the timeout. The caller calls
     * {@link Entry#done()} when the result completes.
     *
     * @param result  the result of the operation, which the timeout completes with an error
     *                classified {@link GraphQLErrorType#TIMEOUT}
     * @param input   the input of the operation, which the timeout cancels, if it is known: the
     *                executor cancels the execution of a request when its result completes
     * @param timeout the timeout
     * @return the entry of the operation
     */
    Entry register(CompletableFuture<ExecutionResult> result, @Nullable ExecutionInput input, Duration timeout) {
        return register(result, input, timeout, null);
    }

    /**
     * Times out an operation unless it completes within the timeout. The caller calls
     * {@link Entry#done()} when the result completes.
     *
     * @param result  the result of the operation, which the timeout completes with an error
     *                classified {@link GraphQLErrorType#TIMEOUT}
     * @param input   the input of the operation, which the timeout cancels, if it is known: the
     *                executor cancels the execution of a request when its result completes
     * @param timeout the timeout
     * @param stop    what stops the operation when it times out, such as interrupting the threads
     *                that run its resolvers, if anything: it runs as soon as the operation times
     *                out, apart from the completer, whose workers may be the ones those
     *                resolvers hold, so that completing the result never waits for them
     * @return the entry of the operation
     */
    Entry register(CompletableFuture<ExecutionResult> result, @Nullable ExecutionInput input, Duration timeout,
                   @Nullable Runnable stop) {
        return register(result, input, timeout, deadlineNanos(timeout), stop);
    }

    /**
     * Times out an operation unless it completes before a deadline that was set already, which
     * another part of the same request may share.
     *
     * @param result        the result of the operation
     * @param input         the input of the operation, if it is known
     * @param timeout       the timeout that the deadline was set with
     * @param deadlineNanos when the deadline passes, as {@link #deadlineNanos(Duration)} gives it
     * @param stop          what stops the operation when it times out, if anything
     * @return the entry of the operation
     */
    Entry register(CompletableFuture<ExecutionResult> result, @Nullable ExecutionInput input, Duration timeout,
                   long deadlineNanos, @Nullable Runnable stop) {
        long needed = tick(nanos(timeout));
        Entry entry = new Entry(deadlineNanos, needed, timeout, result, input);
        entry.stop = stop;
        return add(entry, needed);
    }

    /**
     * Runs an action on the completer unless the value completes within the timeout. The caller
     * calls {@link Entry#done()} when the value completes.
     *
     * @param value   the pending value
     * @param timeout the timeout
     * @param expire  ends the value, given {@link GraphQLErrorType#TIMEOUT}, or
     *                {@link GraphQLErrorType#UNAVAILABLE} when the sweeper closes first
     * @param stop    stops what still works on the value, on the stopper, so that ending the value
     *                does not wait for it, or once the value is ended if the stopper cannot run it
     * @return the entry of the value
     */
    Entry watch(CompletableFuture<?> value, Duration timeout, Consumer<GraphQLErrorType> expire, Runnable stop) {
        long needed = tick(nanos(timeout));
        Entry entry = new Entry(deadlineNanos(timeout), needed, timeout, value, null);
        entry.expire = expire;
        entry.stop = stop;
        return add(entry, needed);
    }

    private Entry add(Entry entry, long needed) {
        Entry previous = tail.getAndSet(entry);
        // links the entry for the sweeper, which may see the tail before the link; a release
        // store, so that the sweeper sees the entry's fields, without a full fence
        Entry.NEXT_ENTRY.setRelease(previous, entry);
        if (closed) {
            // the sweeper ended the operations in flight when it closed, perhaps before this one
            settle(entry, Entry.SHUT_DOWN, SHUTDOWN_MESSAGE);
            return entry;
        }
        if (!running.get() && running.compareAndSet(false, true)) {
            start(needed);
        } else if (needed < tick) {
            shorten(needed);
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

    /**
     * @return the sweeper's current tick, in nanoseconds
     */
    long tickNanos() {
        return tick;
    }

    /**
     * @return how long until the next sweep, in nanoseconds, or {@link Long#MAX_VALUE} when none
     * is scheduled
     */
    long nextSweepNanos() {
        synchronized (lock) {
            ScheduledFuture<?> next = scheduled;
            return next == null || next.isDone() ? Long.MAX_VALUE : next.getDelay(TimeUnit.NANOSECONDS);
        }
    }

    /**
     * Stops the sweeper for good. The operations still in flight are completed with an error
     * classified {@link GraphQLErrorType#UNAVAILABLE}, rather than as timeouts, and cancelled, as
     * are those registered after. Closing waits, for the close wait at most, until they are ended,
     * so that what ending them releases, such as an operation's data loader registry, which the
     * application context destroys, is released while the context still runs.
     */
    @Override
    public void close() {
        long deadline = System.nanoTime() + closeWait;
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            if (scheduled != null) {
                scheduled.cancel(false);
            }
        }
        try {
            // on the sweeper's thread, which owns the list
            scheduler.execute(this::drain);
        } catch (RejectedExecutionException e) {
            // already shut down
        }
        // the drain runs once a sweep that is still running ends, however long that takes: the
        // executor is never shut down now, which would drop it, and its thread is a daemon
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(closeWait, TimeUnit.NANOSECONDS)) {
                LOG.debug("A sweep was still running when the timeouts of operations closed: the operations in flight are ended once it ends");
                return;
            }
            CompletableFuture<Void> ending = ended;
            if (ending != null) {
                ending.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            }
        } catch (TimeoutException e) {
            LOG.debug("The operations in flight were still being ended when the timeouts of operations closed");
        } catch (ExecutionException e) {
            // ending an operation completes its future whatever happens
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * @return the tick of a timeout: a tenth of it, within the bounds
     */
    static long tick(long timeoutNanos) {
        return Math.max(MIN_TICK, Math.min(timeoutNanos / 10, MAX_TICK));
    }

    /**
     * @param timeout a timeout that starts now, of any length
     * @return when it passes, as {@link System#nanoTime()}
     */
    static long deadlineNanos(Duration timeout) {
        return System.nanoTime() + nanos(timeout);
    }

    private static long nanos(Duration timeout) {
        // clamped before converting, which fails for durations beyond about 292 years either way
        if (timeout.compareTo(LONGEST) > 0) {
            return MAX_TIMEOUT;
        }
        if (timeout.compareTo(MOST_NEGATIVE) < 0) {
            // a negative timeout is past, as it was with CompletableFuture.completeOnTimeout
            return -MAX_TIMEOUT;
        }
        return timeout.toNanos();
    }

    private void start(long needed) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            tick = Math.min(tick, needed);
            pendingTick = Math.min(pendingTick, needed);
            // the first sweep walks at once, and sets the tick that the operations in the list
            // need: one that registered as the sweeper stopped may need a shorter tick than the
            // operation that starts it
            scheduleLocked(0);
        }
    }

    /**
     * Shortens the tick for an operation with a shorter timeout than the sweeper has seen, and
     * brings the next sweep forward if it is further away than the new tick.
     */
    private void shorten(long needed) {
        synchronized (lock) {
            if (closed || needed >= tick) {
                return;
            }
            tick = needed;
            pendingTick = Math.min(pendingTick, needed);
            ScheduledFuture<?> next = scheduled;
            // a sweep that is running reschedules itself with the new tick
            if (next != null && next.getDelay(TimeUnit.NANOSECONDS) > needed && next.cancel(false)) {
                scheduleLocked(needed);
            }
        }
    }

    private void reschedule(long started, long needed, @Nullable Entry walked) {
        long chosen;
        synchronized (lock) {
            if (closed) {
                return;
            }
            // relax the tick to what remaining operations need, keeping any shorter tick queued
            // concurrently via start()/shorten() while this sweep walked
            long previous = tick;
            long next = Math.min(needed, pendingTick);
            if (next > previous) {
                tick = next;
                // an operation that registered after the walk read the tail is not in what the
                // walk kept, and did not shorten the tick if it needed no shorter tick than the
                // previous one: the tick is kept until a walk sees it. Both the tail and the tick
                // are volatile, so either this sees its entry, or it sees the longer tick and
                // shortens it once this releases the lock
                if (tail.get() != walked) {
                    tick = previous;
                }
            } else {
                tick = next;
            }
            // the tick counts from the start of the sweep, so the time spent walking is not added
            scheduleLocked(Math.max(0, tick - (System.nanoTime() - started)));
            chosen = tick;
        }
        LongConsumer hook = afterReschedule;
        if (hook != null) {
            hook.accept(chosen);
        }
    }

    /**
     * Stops the sweeper, unless an operation registered meanwhile.
     */
    private void stop() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            // the next start picks the tick again
            tick = MAX_TICK;
            pendingTick = MAX_TICK;
            scheduled = null;
            running.set(false);
        }
        // an operation that added an entry before the sweeper stopped saw it running, so the
        // sweeper sees its entry here and starts again, unless an operation registering now has
        if (tail.get() != head && running.compareAndSet(false, true)) {
            start(MAX_TICK);
        }
    }

    private void scheduleLocked(long delay) {
        try {
            scheduled = scheduler.schedule(sweep, delay, TimeUnit.NANOSECONDS);
        } catch (RejectedExecutionException e) {
            // closed
        }
    }

    private void sweep() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            pendingTick = MAX_TICK;
        }
        long started = System.nanoTime();
        boolean active = true;
        keptTick = MAX_TICK;
        walkedTail = null;
        try {
            active = walk(started) || tail.get() != head;
        } finally {
            // the sweeper keeps ticking whatever happens to one walk
            if (active) {
                lastActive = started;
                reschedule(started, keptTick, walkedTail);
            } else if (started - lastActive < linger) {
                reschedule(started, MAX_TICK, walkedTail);
            } else {
                stop();
            }
        }
    }

    /**
     * Walks the list once, as far as the tail when the walk starts, so that operations added
     * during the walk never keep it from finishing: unlinks the entries of finished operations
     * and times out those past their deadline.
     *
     * @return whether the list had any entry
     */
    private boolean walk(long now) {
        Entry last = tail.get();
        walkedTail = last;
        Runnable hook = afterSnapshot;
        if (hook != null) {
            hook.run();
        }
        Entry previous = head;
        if (last == previous) {
            return false;
        }
        Entry entry = previous.next();
        boolean any = entry != null;
        while (entry != null) {
            Entry next = entry.next();
            if (!expire(entry, now)) {
                keptTick = Math.min(keptTick, entry.tick);
                previous = entry;
            } else if (previous == head) {
                // the first entry becomes the head, as a queue's poll does. The old one lets go of
                // it: whoever still holds the entry of a finished operation, such as the caller of
                // one that defers fragments, would hold every later entry through its link
                head = entry;
                previous.next = null;
                previous = entry;
            } else if (next != null) {
                // only the sweeper reads the links of entries that have a next one, and their
                // operations no longer write them
                previous.next = next;
                entry.next = null;
            } else {
                // the last entry, which an operation that is being added may link to, goes later
                previous = entry;
            }
            if (entry == last) {
                break;
            }
            entry = next;
        }
        return any;
    }

    /**
     * Ends the operations in flight when the sweeper closes. An operation registered after it
     * reads the tail sees that the sweeper is closed and ends itself.
     */
    private void drain() {
        Entry last = tail.get();
        Entry entry = head;
        // the operations that no thread could be started to end
        List<Runnable> undispatched = new ArrayList<>();
        // the operations handed to the shutdown completer, which closing waits for
        List<CompletableFuture<Void>> ending = new ArrayList<>();
        while (entry != last) {
            Entry next = entry.next();
            int spins = 0;
            while (next == null) {
                // an operation between swapping the tail and linking its entry, a few instructions
                if (++spins < 64) {
                    Thread.onSpinWait();
                } else if (spins < 256) {
                    Thread.yield();
                } else {
                    LockSupport.parkNanos(10_000L);
                }
                next = entry.next();
            }
            Runnable shutDown = shutDown(next);
            if (shutDown != null) {
                CompletableFuture<Void> done = new CompletableFuture<>();
                try {
                    shutdownCompleter.execute(() -> {
                        try {
                            shutDown.run();
                        } finally {
                            done.complete(null);
                        }
                    });
                    ending.add(done);
                } catch (RuntimeException | Error e) {
                    // such as a thread that could not be created: the others are still ended
                    LOG.warn("An operation could not be ended on a thread of its own as the timeouts of operations closed", e);
                    undispatched.add(shutDown);
                }
            }
            // as the walk does, so that an entry that is held does not hold the ones after it
            entry.next = null;
            entry = next;
        }
        head = last;
        ended = CompletableFuture.allOf(ending.toArray(CompletableFuture[]::new));
        // last, on this thread, once every other operation is handed over: their callbacks may
        // wait, but none of the operations is left running
        for (Runnable shutDown : undispatched) {
            shutDown.run();
        }
    }

    /**
     * Lets go of an operation that closing ends, unless it is finished, and has the stopper stop
     * it, as a timeout does, before it is completed: what completing it runs may wait for what
     * stopping it ends, such as a resolver that blocks.
     *
     * @return what completes it with an error and cancels it, or {@code null} if it is finished
     */
    private @Nullable Runnable shutDown(Entry entry) {
        if (!entry.claim(Entry.SHUT_DOWN)) {
            return null;
        }
        Consumer<GraphQLErrorType> expire = entry.expire;
        if (expire != null) {
            return expiry(entry, expire, GraphQLErrorType.UNAVAILABLE);
        }
        CompletableFuture<ExecutionResult> future = entry.operation();
        ExecutionInput input = entry.input;
        Runnable stop = entry.stop;
        entry.done();
        if (future == null) {
            return null;
        }
        stopOperation(stop);
        return () -> end(future, input, GraphQLErrorType.UNAVAILABLE, SHUTDOWN_MESSAGE);
    }

    /**
     * Lets go of a pending value that the sweeper claimed, and has the stopper stop what works on it.
     *
     * @return what ends the value, and then stops what works on it if the stopper could not
     */
    private Runnable expiry(Entry entry, Consumer<GraphQLErrorType> expire, GraphQLErrorType type) {
        Runnable stop = entry.stop;
        entry.done();
        if (stop == null || stopOperation(stop)) {
            return () -> expire.accept(type);
        }
        return () -> {
            try {
                expire.accept(type);
            } finally {
                stop.run();
            }
        };
    }

    /**
     * Has the stopper stop an operation that the sweeper ends, if it has what stops it.
     *
     * @return whether the stopper took it
     */
    private boolean stopOperation(@Nullable Runnable stop) {
        if (stop == null) {
            return false;
        }
        try {
            stopper.execute(stop);
            return true;
        } catch (RuntimeException | Error e) {
            // such as a thread that could not be created: the completion stops it too
            LOG.warn("An operation that the sweeper ended could not be stopped on a thread of its own", e);
            return false;
        }
    }

    /**
     * @return whether the entry can leave the list: its operation is finished or timed out
     */
    private boolean expire(Entry entry, long now) {
        CompletableFuture<?> future = entry.result;
        if (future == null) {
            return true;
        }
        if (future.isDone()) {
            entry.done();
            return true;
        }
        if (now - entry.deadline < 0) {
            return false;
        }
        settle(entry, Entry.TIMED_OUT, "The operation did not complete within " + entry.timeout);
        return true;
    }

    /**
     * Lets go of an operation, and has the completer complete it with an error and cancel it,
     * unless it is finished.
     *
     * @param outcome {@link Entry#TIMED_OUT}, or {@link Entry#SHUT_DOWN} for an operation that
     *                closing ends, whose error is classified {@link GraphQLErrorType#UNAVAILABLE}
     */
    private void settle(Entry entry, int outcome, String message) {
        if (!entry.claim(outcome)) {
            // the operation completed, or the sweeper is already ending it
            return;
        }
        GraphQLErrorType type = outcome == Entry.SHUT_DOWN ? GraphQLErrorType.UNAVAILABLE : GraphQLErrorType.TIMEOUT;
        Consumer<GraphQLErrorType> expire = entry.expire;
        if (expire != null) {
            complete(expiry(entry, expire, type));
            return;
        }
        // only the claim's owner reads the result and the input, which only the completion of
        // the result clears: it is the owner, or a client that cancelled the result and so
        // cancelled the input too
        CompletableFuture<ExecutionResult> future = entry.operation();
        ExecutionInput input = entry.input;
        Runnable stop = entry.stop;
        entry.done();
        if (future == null) {
            return;
        }
        stopOperation(stop);
        complete(() -> end(future, input, type, message));
    }

    /**
     * Has the completer end what the sweeper claimed, or ends it here when it cannot.
     */
    private void complete(Runnable timeOut) {
        try {
            completer.execute(timeOut);
        } catch (RejectedExecutionException e) {
            timeOut.run();
        } catch (RuntimeException | Error e) {
            // such as a thread that could not be created: the claim is taken and the entry let
            // go, so nothing else would complete it
            LOG.warn("What timed out could not be completed on a thread of its own", e);
            timeOut.run();
        }
    }

    private void end(CompletableFuture<ExecutionResult> future, @Nullable ExecutionInput input, GraphQLErrorType type,
                     String message) {
        try {
            future.complete(errorResult.apply(type, message));
        } catch (RuntimeException e) {
            LOG.error("An operation could not be timed out", e);
        }
        try {
            // the operation can no longer complete its result, so its execution is stopped, and
            // the pending values of its data fetchers are cancelled
            if (input != null) {
                input.cancel();
                InFlightFetches fetches = input.getGraphQLContext().get(InFlightFetches.KEY);
                if (fetches != null) {
                    fetches.cancel();
                }
            }
        } catch (RuntimeException e) {
            LOG.error("An operation could not be timed out", e);
        }
    }

    /**
     * The entry of an operation in the sweeper's list.
     */
    static final class Entry {

        static final int PENDING = 0;
        static final int COMPLETED = 1;
        static final int TIMED_OUT = 2;
        static final int SHUT_DOWN = 3;

        private static final VarHandle NEXT_ENTRY;
        private static final VarHandle ENTRY_STATE;

        static {
            try {
                MethodHandles.Lookup lookup = MethodHandles.lookup();
                NEXT_ENTRY = lookup.findVarHandle(Entry.class, "next", Entry.class);
                ENTRY_STATE = lookup.findVarHandle(Entry.class, "state", int.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private @Nullable Entry next;
        private volatile int state;
        private final long deadline;
        private final long tick;
        private final @Nullable Duration timeout;
        /**
         * The result of an operation, or the pending value of a field, which has {@link #expire}.
         */
        private volatile @Nullable CompletableFuture<?> result;
        private volatile @Nullable ExecutionInput input;
        private volatile @Nullable Consumer<GraphQLErrorType> expire;
        /**
         * What stops the operation when it times out, which only the claim's owner reads.
         */
        private volatile @Nullable Runnable stop;

        private Entry() {
            this(0, MAX_TICK, null, null, null);
        }

        private Entry(long deadline, long tick, @Nullable Duration timeout, @Nullable CompletableFuture<?> result,
                      @Nullable ExecutionInput input) {
            this.deadline = deadline;
            this.tick = tick;
            this.timeout = timeout;
            this.result = result;
            this.input = input;
        }

        /**
         * @return the next entry, as its operation linked it
         */
        private @Nullable Entry next() {
            return (Entry) NEXT_ENTRY.getAcquire(this);
        }

        /**
         * Claims the right to complete the result of the operation, before completing it: the
         * operation's own result is dropped once the sweeper has claimed it to time it out.
         *
         * @return whether the caller may complete the result
         */
        boolean complete() {
            return claim(COMPLETED);
        }

        /**
         * @return whether the sweeper has claimed the operation to time it out
         */
        boolean isTimedOut() {
            return state == TIMED_OUT;
        }

        /**
         * @return whether the sweeper has claimed the operation to end it with an error, because it
         * timed out or because the sweeper closed
         */
        boolean isEnded() {
            int current = state;
            return current == TIMED_OUT || current == SHUT_DOWN;
        }

        private boolean claim(int outcome) {
            return state == PENDING && ENTRY_STATE.compareAndSet(this, PENDING, outcome);
        }

        /**
         * Lets go of the operation, whose result has completed.
         */
        void done() {
            result = null;
            input = null;
            stop = null;
            expire = null;
        }

        @SuppressWarnings("unchecked")
        private @Nullable CompletableFuture<ExecutionResult> operation() {
            return (CompletableFuture<ExecutionResult>) result;
        }

        /**
         * @return whether the entry links to one after it, for tests
         */
        boolean isLinked() {
            return next() != null;
        }

        /**
         * @return whether the entry still holds the result of its operation
         */
        boolean holdsResult() {
            return result != null;
        }
    }
}
