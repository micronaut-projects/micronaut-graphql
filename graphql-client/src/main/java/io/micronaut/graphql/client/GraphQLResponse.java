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

import io.micronaut.core.annotation.Introspected;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A response of a GraphQL operation that a {@link io.micronaut.graphql.client.annotation.GraphQLClient}
 * method returns whole: its data, as the type of the method, with its errors and extensions.
 * Unlike a method that returns the data alone, a method that returns a response gives the
 * partial data of a response with errors, rather than failing.
 *
 * @param data       the value of the data that the method selects, converted to its type, or
 *                   null if the data, or the value, is null
 * @param errors     the errors of the response
 * @param extensions the extensions of the response
 * @param <T>        the type of the data
 * @since 6.0.0
 */
@Introspected
public record GraphQLResponse<T>(@Nullable T data, List<GraphQLResponseError> errors, Map<String, Object> extensions) {

    /**
     * @param data       the data
     * @param errors     the errors
     * @param extensions the extensions
     */
    public GraphQLResponse {
        errors = List.copyOf(errors);
        // the values of extensions may be null
        extensions = Collections.unmodifiableMap(new LinkedHashMap<>(extensions));
    }

    /**
     * @return whether the response has errors
     */
    public boolean hasErrors() {
        return !errors.isEmpty();
    }
}
