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

/**
 * Receives depth and complexity measurements for each GraphQL operation before execution,
 * including operations allowed through in observe-only mode.
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLProtectionListener {

    /**
     * Called once per operation after depth and complexity are measured and before enforcing
     * configured limits. The {@code GraphQLContext} of the input tells which request was measured:
     * the default {@link GraphQLExecutor}, which also serves HTTP and WebSocket, puts the
     * {@link GraphQLRequest} into it and, for a request over HTTP or WebSocket, the
     * {@code HttpRequest}. Both can be missing if the application calls the {@code GraphQL} bean
     * itself, with an input of its own.
     *
     * @param measurement    the operation's depth and complexity measurement
     * @param executionInput the input of the measured execution
     */
    void onMeasured(GraphQLProtectionMeasurement measurement, ExecutionInput executionInput);
}
