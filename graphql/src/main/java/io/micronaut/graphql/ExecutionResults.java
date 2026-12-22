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

import graphql.ExecutionResult;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscription;
import reactor.core.publisher.BaseSubscriber;

/**
 * Releases the results of operations that are not delivered.
 *
 * @since 6.0.0
 */
@Internal
public final class ExecutionResults {

    private ExecutionResults() {
    }

    /**
     * Releases a result that no one will receive, such as that of an operation whose client left
     * as it completed. The events of a subscription are subscribed to and cancelled at once, which
     * is the only way to tell their source that they are not wanted.
     *
     * @param result the result
     */
    public static void discard(@Nullable ExecutionResult result) {
        if (result != null && result.isDataPresent() && result.getData() instanceof Publisher<?> events) {
            events.subscribe(new BaseSubscriber<Object>() {
                @Override
                protected void hookOnSubscribe(Subscription subscription) {
                    subscription.cancel();
                }

                @Override
                protected void hookOnError(Throwable throwable) {
                    // no one is told of the failure of events that are not delivered
                }
            });
        }
    }
}
