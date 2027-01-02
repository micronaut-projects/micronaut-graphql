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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * The threads that a request that has a deadline runs on, which are its own.
 *
 * @since 6.0.0
 */
@Internal
final class OwnThreads {
    /**
     * The request's entry in the sweeper, through which the sweeper claims it to end it.
     */
    @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
    volatile TimeoutSweeper.@Nullable Entry deadline;

    private final Executor starter;
    private final Set<Thread> running = ConcurrentHashMap.newKeySet();
    private final List<Runnable> onStop = new ArrayList<>(1);
    private final Duration timeout;
    private final long deadlineNanos;
    private volatile boolean stopped;

    /**
     * @param starter       what starts the request's tasks, each on a new thread
     * @param timeout       the timeout of the request
     * @param deadlineNanos when the deadline passes, as {@link System#nanoTime()}
     */
    OwnThreads(Executor starter, Duration timeout, long deadlineNanos) {
        this.starter = starter;
        this.timeout = timeout;
        this.deadlineNanos = deadlineNanos;
    }

    /**
     * @return the timeout of the request
     */
    Duration timeout() {
        return timeout;
    }

    /**
     * @return when the deadline of the request passes, as {@link System#nanoTime()}
     */
    long deadlineNanos() {
        return deadlineNanos;
    }

    /**
     * Runs a task on a new thread, unless the request was stopped.
     *
     * @param task the task
     */
    void start(Runnable task) {
        starter.execute(PropagatedContext.wrapCurrent(() -> {
            Thread thread = Thread.currentThread();
            running.add(thread);
            try {
                if (!stopped) {
                    task.run();
                }
            } finally {
                running.remove(thread);
                // an interrupt that arrives as the task ends is not left to the end of the thread
                Thread.interrupted();
            }
        }));
    }

    /**
     * @return whether the request was stopped, or the sweeper claimed it to end it
     */
    boolean isEnded() {
        TimeoutSweeper.Entry entry = deadline;
        return stopped || entry != null && entry.isEnded();
    }

    /**
     * @return whether the current thread is one of the request's own
     */
    boolean isCurrent() {
        return running.contains(Thread.currentThread());
    }

    /**
     * Runs an action when the request is stopped, or now if it already was.
     *
     * @param action the action
     */
    void onStop(Runnable action) {
        synchronized (this) {
            if (!stopped) {
                onStop.add(action);
                return;
            }
        }
        action.run();
    }

    /**
     * Stops the request: a task is no longer started, and the actions to run when it stops run.
     */
    void stop() {
        List<Runnable> actions;
        synchronized (this) {
            stopped = true;
            actions = new ArrayList<>(onStop);
            onStop.clear();
        }
        for (Runnable action : actions) {
            action.run();
        }
    }

    /**
     * Interrupts the threads that run a task of the request. They are the request's own, and
     * run nothing else.
     */
    void interrupt() {
        for (Thread thread : running) {
            thread.interrupt();
        }
    }
}
