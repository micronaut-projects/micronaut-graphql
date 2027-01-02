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
package io.micronaut.graphql.client.interceptor;

import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.client.GraphQLClientObserver;
import io.micronaut.graphql.client.GraphQLClientObserver.Call;
import io.micronaut.graphql.client.GraphQLClientObserver.Observation;
import io.micronaut.graphql.client.GraphQLClientObserver.Outcome;
import io.micronaut.graphql.client.GraphQLResponseError;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Tells the {@link GraphQLClientObserver} beans of each call. Without one, a result is the one
 * that is built from the responses, with no operator added to it.
 *
 * @since 6.0.0
 */
@Internal
final class CallObservers {

    private static final Logger LOG = LoggerFactory.getLogger(CallObservers.class);

    private final List<GraphQLClientObserver> observers;
    private final Function<@Nullable JsonNode, List<GraphQLResponseError>> errors;
    // the observers and callbacks whose failure has been logged as a warning
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    /**
     * @param observers the observer beans
     * @param errors    reads the errors of a response
     */
    CallObservers(List<GraphQLClientObserver> observers, Function<@Nullable JsonNode, List<GraphQLResponseError>> errors) {
        this.observers = List.copyOf(observers);
        this.errors = errors;
    }

    /**
     * @param call       describes the call
     * @param cumulative whether each response has the errors of the ones before it
     * @param responses  the responses of the operation
     * @param result     builds the value of the method from the responses
     * @param <T>        the type of the value
     * @return the value, each subscription of which is an observed call
     */
    <T> Mono<T> value(Supplier<Call> call, boolean cumulative, Flux<JsonNode> responses, Function<Flux<JsonNode>, Mono<T>> result) {
        if (observers.isEmpty()) {
            return result.apply(responses);
        }
        return Mono.defer(() -> {
            ObservedCall observed = new ObservedCall(call.get(), cumulative);
            // not on completion: a subscriber may cancel once it has the value
            return result.apply(responses.doOnNext(observed::response))
                .doOnSuccess(value -> observed.end(Outcome.COMPLETED, null))
                .doOnError(failure -> observed.end(Outcome.FAILED, failure))
                .doOnCancel(() -> observed.end(Outcome.CANCELLED, null));
        });
    }

    /**
     * @param call       describes the call
     * @param cumulative whether each response has the errors of the ones before it
     * @param responses  the responses of the operation
     * @param result     builds the values of the method from the responses
     * @param <T>        the type of the values
     * @return the values, each subscription of which is an observed call
     */
    <T> Flux<T> values(Supplier<Call> call, boolean cumulative, Flux<JsonNode> responses, Function<Flux<JsonNode>, Flux<T>> result) {
        if (observers.isEmpty()) {
            return result.apply(responses);
        }
        return Flux.defer(() -> {
            ObservedCall observed = new ObservedCall(call.get(), cumulative);
            return result.apply(responses.doOnNext(observed::response))
                .doOnComplete(() -> observed.end(Outcome.COMPLETED, null))
                .doOnError(failure -> observed.end(Outcome.FAILED, failure))
                .doOnCancel(() -> observed.end(Outcome.CANCELLED, null));
        });
    }

    private void guard(GraphQLClientObserver observer, String callback, Runnable action) {
        // JVM errors too: one thrown on would leave the caller with no signal, and the next observers with no end
        try {
            action.run();
        } catch (Throwable e) {
            // the trace is left to DEBUG: a message may quote what the service sent
            if (warned.add(observer.getClass().getName() + '.' + callback)) {
                LOG.warn("The {} callback of the GraphQL client observer {} threw {}. It is logged at DEBUG from now on",
                    callback, observer.getClass().getName(), e.getClass().getName());
            }
            LOG.debug("The {} callback of the GraphQL client observer {} failed", callback, observer.getClass().getName(), e);
        }
    }

    private final class ObservedCall {

        private final List<Started> started = new ArrayList<>(observers.size());
        private final boolean cumulative;
        private final AtomicBoolean ended = new AtomicBoolean();
        // the errors given so far of a cumulative result, whose responses arrive one at a time
        private int given;

        ObservedCall(Call call, boolean cumulative) {
            this.cumulative = cumulative;
            for (GraphQLClientObserver observer : observers) {
                guard(observer, "start", () -> started.add(new Started(observer,
                    Objects.requireNonNull(observer.start(call), "start returned null"))));
            }
        }

        void response(JsonNode response) {
            List<GraphQLResponseError> all = errors.apply(response.get("errors"));
            if (all.size() <= given || ended.get()) {
                return;
            }
            List<GraphQLResponseError> fresh = Collections.unmodifiableList(all.subList(given, all.size()));
            if (cumulative) {
                given = all.size();
            }
            for (Started one : started) {
                guard(one.observer(), "errors", () -> one.observation().errors(fresh));
            }
        }

        void end(Outcome outcome, @Nullable Throwable failure) {
            if (ended.compareAndSet(false, true)) {
                for (Started one : started) {
                    guard(one.observer(), "end", () -> one.observation().end(outcome, failure));
                }
            }
        }
    }

    /**
     * @param clientId      the id of the client
     * @param operationName the name of the operation, or null
     * @param type          the type of the operation
     */
    record ClientCall(String clientId, @Nullable String operationName, String type) implements Call {
    }

    private record Started(GraphQLClientObserver observer, Observation observation) {
    }
}
