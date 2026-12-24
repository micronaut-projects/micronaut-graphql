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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs what ends the work of a request, such as cancelling it or telling its observers, in the
 * context of the request, on whatever thread ends it. An element of the context that cannot be
 * restored on that thread must not keep the work from ending: the action then runs without the context.
 *
 * @since 6.0.0
 */
@Internal
final class ContextCleanup {

    private static final Logger LOG = LoggerFactory.getLogger(ContextCleanup.class);

    private ContextCleanup() {
    }

    /**
     * Runs an action exactly once.
     *
     * @param context the context of the request, or {@code null} to run in that of the thread
     * @param action  the action, whose failure is thrown
     */
    static void run(@Nullable PropagatedContext context, Runnable action) {
        if (context == null) {
            action.run();
            return;
        }
        AtomicBoolean started = new AtomicBoolean();
        try {
            context.propagate(() -> {
                started.set(true);
                action.run();
            });
        } catch (Throwable e) {
            if (started.get()) {
                throw e;
            }
            LOG.warn("The context of a GraphQL request could not be restored to end it, which happens without it", e);
            action.run();
        }
    }
}
