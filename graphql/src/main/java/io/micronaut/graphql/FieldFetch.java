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

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The fetch of a field that has a timeout. Whoever starts work for that field alone, such as the
 * task of a resolver method or the subscription to a publisher, registers it here where it starts,
 * so that the timeout may cancel it, however an instrumentation wraps the value on its way. A
 * pending value that the application gave, such as a future or the value of a data loader, may be
 * shared: it is not registered, and is left alone.
 */
@Internal
public final class FieldFetch {

    private static final Logger LOG = LoggerFactory.getLogger(FieldFetch.class);
    private static final ScopedValue<FieldFetch> CURRENT = ScopedValue.newInstance();

    private final DataFetchingEnvironment environment;
    private final List<Runnable> cancellations = new ArrayList<>(2);
    private volatile boolean cancelled;

    FieldFetch(DataFetchingEnvironment environment) {
        this.environment = environment;
    }

    /**
     * Finds the fetch of a field, on the thread that calls its data fetcher. A data fetcher can
     * complete a value that another field waits for, whose own fields are then fetched within its
     * call: they are not taken for the field that is being timed.
     *
     * @param environment the environment of the field
     * @return the fetch, or {@code null} if the field has no timeout
     */
    public static @Nullable FieldFetch current(DataFetchingEnvironment environment) {
        if (!CURRENT.isBound()) {
            return null;
        }
        FieldFetch fetch = CURRENT.get();
        return fetch.environment == environment
                || (fetch.environment.getGraphQlContext() == environment.getGraphQlContext()
                && fetch.environment.getExecutionStepInfo().getPath().equals(environment.getExecutionStepInfo().getPath()))
                ? fetch : null;
    }

    /**
     * Registers what cancels work that was started for the field alone. It runs at once if the
     * field has timed out already.
     *
     * @param cancellation cancels the work
     */
    public void onCancel(Runnable cancellation) {
        synchronized (cancellations) {
            if (!cancelled) {
                cancellations.add(cancellation);
                return;
            }
        }
        cancelQuietly(cancellation);
    }

    /**
     * Registers a pending value that was made for the field alone.
     *
     * @param value the value
     * @param <T>   the type of the value
     * @return the value
     */
    public <T> CompletableFuture<T> own(CompletableFuture<T> value) {
        onCancel(() -> value.cancel(true));
        return value;
    }

    /**
     * @return whether the field timed out
     */
    public boolean isCancelled() {
        return cancelled;
    }

    @Nullable Object call(DataFetcher<?> dataFetcher) throws Exception {
        return ScopedValue.where(CURRENT, this).<Object, Exception>call(() -> dataFetcher.get(environment));
    }

    /**
     * Cancels the work that was started for the field alone, which can run code of the application.
     */
    void cancel() {
        List<Runnable> registered;
        synchronized (cancellations) {
            cancelled = true;
            registered = List.copyOf(cancellations);
            cancellations.clear();
        }
        registered.forEach(FieldFetch::cancelQuietly);
    }

    private static void cancelQuietly(Runnable cancellation) {
        try {
            cancellation.run();
        } catch (RuntimeException | Error e) {
            LOG.warn("The work of a field that timed out could not be cancelled", e);
        }
    }
}
