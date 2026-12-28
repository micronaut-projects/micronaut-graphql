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
package io.micronaut.graphql.client;

import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Observes the calls of the {@link io.micronaut.graphql.client.annotation.GraphQLClient} methods
 * from start to end, with the errors of each response, which an HTTP client filter has to read
 * from the body, and with subscriptions over a WebSocket, to which filters do not apply. A call is
 * one subscription to the result of a method, so a retry by the caller is another call, while a
 * reconnection of a WebSocket and the retry of an automatic persisted query are part of the same
 * one. A method that fails before there is a result to subscribe to, such as a blocking one called
 * on an event loop, gives no call.
 *
 * <p>Every bean of this type is told of every call, in their order, see
 * {@link io.micronaut.core.annotation.Order}. An observer must not block, as it is often called
 * on an event loop. What it throws, an {@link Error} included, changes nothing about the call or
 * the other observers. The first failure of each callback is logged as a warning, later ones and the
 * traces at DEBUG.</p>
 *
 * <p>The observers are created with the first client, so one that injects a client fails with
 * a circular dependency: inject a {@link io.micronaut.context.BeanProvider} of the client, and get
 * the client when it is used.</p>
 *
 * <p>Take care with what is logged: the id of a client can be a URL that contains credentials, and
 * the message of an error or of a failure can quote the values of variables.</p>
 *
 * @since 6.0.0
 */
@Experimental
@FunctionalInterface
public interface GraphQLClientObserver {

    /**
     * Called when a call starts, on the thread that subscribes to its result.
     *
     * @param call the call
     * @return what is told of the rest of this call
     */
    Observation start(Call call);

    /**
     * A call of a client method.
     */
    interface Call {

        /**
         * @return the id of the {@link io.micronaut.graphql.client.annotation.GraphQLClient}: its
         * URL, which can contain credentials, or service id
         */
        String clientId();

        /**
         * @return the name of the operation in its document, or null if it is anonymous
         */
        @Nullable String operationName();

        /**
         * @return the type of the operation: {@code query}, {@code mutation} or
         * {@code subscription}
         */
        String type();
    }

    /**
     * Is told of one call, on the thread of each signal. {@link #end} is called once.
     * The errors come from the service, and the failure from the service or from the client itself,
     * such as a timeout. Both may hold data of the service and quote the values of variables.
     */
    interface Observation {

        /**
         * Called for each response that has errors, before the response is given to the caller.
         * Of a result delivered incrementally, each error is given once. A call that the caller
         * cancels on another thread may end while this method runs.
         *
         * @param errors the errors, not empty
         */
        default void errors(List<GraphQLResponseError> errors) {
        }

        /**
         * Called when the call ends.
         *
         * @param outcome how it ended
         * @param failure what the caller is given, if the outcome is {@link Outcome#FAILED}, or null
         */
        void end(Outcome outcome, @Nullable Throwable failure);
    }

    /**
     * How a call ended.
     */
    enum Outcome {
        /**
         * The result was given: the value of a method that returns one, or all the events. A
         * method that returns a {@link GraphQLResponse} also completes when the response has
         * GraphQL errors.
         */
        COMPLETED,
        /**
         * The call failed, for example with a {@link GraphQLClientException}.
         */
        FAILED,
        /**
         * The caller cancelled before the end, as one that takes the first events of a
         * subscription does. Cancelling a Kotlin coroutine that called a {@code suspend} method
         * does not cancel the call: the observer is told how the call itself ends.
         */
        CANCELLED
    }
}
