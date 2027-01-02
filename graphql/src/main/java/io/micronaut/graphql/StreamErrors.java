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

import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.function.Supplier;

/**
 * The errors of streams and of the stages of futures.
 *
 * @since 6.0.0
 */
@Internal
public final class StreamErrors {

    private StreamErrors() {
    }

    /**
     * Calls a function within an operator, such as {@code map}. Reactor signals what a function
     * throws to the subscriber, except an {@link Error} that it takes for fatal, such as a
     * {@link LinkageError}: it throws that to the source, and the subscriber is not told, so that the
     * stream never ends, or ends as if nothing had failed. An error is therefore thrown as the
     * cause of a {@link CompletionException}, which is signalled.
     *
     * @param function the function
     * @param <T>      the type of its result
     * @return the result of the function
     */
    public static <T> T signalled(Supplier<T> function) {
        try {
            return function.get();
        } catch (Error e) {
            throw new CompletionException(e);
        }
    }

    /**
     * @param e the exception that a stage completed with, or that waiting for a future threw
     * @return the exception that it wraps, or the exception itself
     */
    public static Throwable unwrap(Throwable e) {
        Throwable cause = e;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    /**
     * Calls a function within an operator, as {@link #signalled(Supplier)} does, in the context of a
     * request: an operator runs on whatever thread gives the stream its next element.
     *
     * @param context  the context of the request
     * @param function the function
     * @param <T>      the type of its result
     * @return the result of the function
     */
    public static <T> T signalled(PropagatedContext context, Supplier<T> function) {
        return signalled(() -> context.propagate(function));
    }
}
