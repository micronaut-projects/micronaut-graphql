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
package io.micronaut.graphql.client.transport;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A GraphQL request that a client sends.
 *
 * @param document      the document
 * @param operationName the operation of the document to run, or null
 * @param variables     the variables
 * @param extensions    the extensions
 * @since 6.0.0
 */
@Internal
public record GraphQLClientRequest(@Nullable String document,
                                   @Nullable String operationName,
                                   Map<String, @Nullable Object> variables,
                                   Map<String, @Nullable Object> extensions) {

    /**
     * @return the request as the body of a GraphQL over HTTP request, or the payload of a
     * {@code subscribe} message
     */
    public Map<String, Object> toBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        if (document != null) {
            body.put("query", document);
        }
        if (operationName != null) {
            body.put("operationName", operationName);
        }
        if (!variables.isEmpty()) {
            body.put("variables", variables);
        }
        if (!extensions.isEmpty()) {
            body.put("extensions", extensions);
        }
        return body;
    }
}
