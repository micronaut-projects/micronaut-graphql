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

import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalExecutionResult;
import graphql.incremental.IncrementalPayload;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Streams the results of an operation that defers fragments: its initial result, then each
 * incremental payload.
 *
 * <p>The payloads of a result of the {@link GraphQLExecutor} cancel the execution and release the
 * operation's data loader registry when they are cancelled or end. A stream that is cancelled
 * once it has the initial result, such as one a client takes only that result from, has not
 * subscribed to them yet, so it subscribes to them and cancels them at once.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
public final class IncrementalResults {

    private IncrementalResults() {
    }

    /**
     * @param request       a request
     * @param configuration the execution configuration
     * @return whether the request may receive incremental results, which the configuration allows
     */
    static boolean areAccepted(GraphQLRequest request, GraphQLExecutionConfiguration configuration) {
        return request.isIncrementalDelivery() && configuration.getIncremental().isEnabled();
    }

    /**
     * @param payload an incremental payload
     * @return whether one of its deferred fragments or streamed items has errors
     */
    public static boolean hasErrors(DelayedIncrementalPartialResult payload) {
        List<IncrementalPayload> items = payload.getIncremental();
        if (items == null) {
            return false;
        }
        for (IncrementalPayload item : items) {
            if (item.getErrors() != null && !item.getErrors().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Streams the results, which are mapped in the context that is current now.
     *
     * @param result  the result of an operation that defers fragments
     * @param initial maps the initial result
     * @param payload maps each incremental payload
     * @param <T>     the type of what is streamed
     * @return the initial result, then each payload
     */
    public static <T> Flux<T> stream(IncrementalExecutionResult result,
                                     Function<? super IncrementalExecutionResult, ? extends T> initial,
                                     Function<? super DelayedIncrementalPartialResult, ? extends T> payload) {
        return stream(result, PropagatedContext.getOrEmpty(), initial, payload);
    }

    /**
     * @param result  the result of an operation that defers fragments
     * @param context the context of the request, in which the results are mapped on whatever thread
     *                gives them
     * @param initial maps the initial result
     * @param payload maps each incremental payload
     * @param <T>     the type of what is streamed
     * @return the initial result, then each payload
     */
    public static <T> Flux<T> stream(IncrementalExecutionResult result,
                                     PropagatedContext context,
                                     Function<? super IncrementalExecutionResult, ? extends T> initial,
                                     Function<? super DelayedIncrementalPartialResult, ? extends T> payload) {
        Supplier<T> first = () -> StreamErrors.signalled(context, () -> initial.apply(result));
        return Flux.defer(() -> {
            @Nullable Publisher<DelayedIncrementalPartialResult> publisher = result.getIncrementalItemPublisher();
            if (publisher == null) {
                return Mono.fromSupplier(first);
            }
            // the payloads are subscribed to once: by the stream, or to cancel them
            AtomicBoolean subscribed = new AtomicBoolean();
            Flux<T> payloads = Flux.defer(() -> subscribed.compareAndSet(false, true)
                    ? Flux.from(publisher).map(item -> StreamErrors.signalled(context, () -> payload.apply(item)))
                    : Flux.empty());
            return Flux.concat(Mono.fromSupplier(first), payloads)
                    .doFinally(signal -> {
                        if (subscribed.compareAndSet(false, true)) {
                            ExecutionResults.cancelUnsubscribed(publisher);
                        }
                    });
        });
    }
}
