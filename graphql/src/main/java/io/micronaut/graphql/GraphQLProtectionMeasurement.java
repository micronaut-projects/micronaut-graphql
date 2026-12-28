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
import graphql.language.OperationDefinition;
import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * Depth and complexity measurements captured for a GraphQL operation before execution.
 *
 * @param operationName         the operation name, or {@code null} for anonymous operations
 * @param operationType         the operation type ({@code QUERY}, {@code MUTATION}, or {@code SUBSCRIPTION})
 * @param depth                 the measured query depth, or {@code null} if not measured
 * @param maxDepth              the configured maximum depth, or {@code null} if disabled
 * @param depthExceeded         whether the measured depth exceeded {@code maxDepth}
 * @param depthObserveOnly      whether depth enforcement is in observe-only mode
 * @param complexity            the measured query complexity, or {@code null} if not measured
 * @param maxComplexity         the configured maximum complexity, or {@code null} if disabled
 * @param complexityExceeded    whether the measured complexity exceeded {@code maxComplexity}
 * @param complexityObserveOnly whether complexity enforcement is in observe-only mode
 * @param executionInput        the input of the measured execution. Its {@code GraphQLContext} tells
 *                              which request was measured: the default {@link GraphQLExecutor},
 *                              which also serves HTTP and WebSocket, puts the {@link GraphQLRequest}
 *                              into it and, for a request over HTTP or WebSocket, the
 *                              {@code HttpRequest}. Both can be missing if the application calls the
 *                              {@code GraphQL} bean itself, with an input of its own. A listener that
 *                              keeps the measurement keeps the input too. {@link #toString()} leaves
 *                              the input out, as its variables may hold what a log must not; code that
 *                              writes the record out in another way has to leave it out itself.
 * @since 6.0.0
 */
public record GraphQLProtectionMeasurement(
        @Nullable String operationName,
        OperationDefinition.Operation operationType,
        @Nullable Integer depth,
        @Nullable Integer maxDepth,
        boolean depthExceeded,
        boolean depthObserveOnly,
        @Nullable Integer complexity,
        @Nullable Integer maxComplexity,
        boolean complexityExceeded,
        boolean complexityObserveOnly,
        ExecutionInput executionInput
) {

    /**
     * Validates non-null measurement fields.
     */
    public GraphQLProtectionMeasurement {
        Objects.requireNonNull(operationType, "operationType");
        Objects.requireNonNull(executionInput, "executionInput");
    }

    @Override
    public String toString() {
        return "GraphQLProtectionMeasurement[operationName=" + operationName
                + ", operationType=" + operationType
                + ", depth=" + depth
                + ", maxDepth=" + maxDepth
                + ", depthExceeded=" + depthExceeded
                + ", depthObserveOnly=" + depthObserveOnly
                + ", complexity=" + complexity
                + ", maxComplexity=" + maxComplexity
                + ", complexityExceeded=" + complexityExceeded
                + ", complexityObserveOnly=" + complexityObserveOnly + ']';
    }
}
