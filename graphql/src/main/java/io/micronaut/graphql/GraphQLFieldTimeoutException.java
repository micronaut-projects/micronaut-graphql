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

import graphql.ErrorClassification;
import graphql.GraphQLError;
import graphql.language.SourceLocation;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;

/**
 * A field whose value was not there within its timeout.
 *
 * @since 6.0.0
 */
public final class GraphQLFieldTimeoutException extends RuntimeException implements GraphQLError {

    private final String coordinate;
    private final Duration timeout;

    GraphQLFieldTimeoutException(String coordinate, Duration timeout) {
        super("The field " + coordinate + " did not complete within " + timeout, null, false, false);
        this.coordinate = coordinate;
        this.timeout = timeout;
    }

    /**
     * @return the field, as {@code Type.field}
     */
    public String getCoordinate() {
        return coordinate;
    }

    /**
     * @return the timeout
     */
    public Duration getTimeout() {
        return timeout;
    }

    @Override
    public @Nullable List<SourceLocation> getLocations() {
        return null;
    }

    @Override
    public ErrorClassification getErrorType() {
        return GraphQLErrorType.TIMEOUT;
    }
}
