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

/**
 * The names of the attributes that a {@link io.micronaut.graphql.client.annotation.GraphQLClient}
 * sets on the HTTP request of an operation, for filters and instrumentation to read. Their values
 * are strings, under the names that the OpenTelemetry semantic conventions give them.
 * The messages of a subscription over a WebSocket share one connection, whose request has none.
 *
 * @since 6.0.0
 */
public final class GraphQLClientAttributes {

    /**
     * The name of the operation in its document. An anonymous operation has no such attribute.
     */
    public static final String OPERATION_NAME = "graphql.operation.name";

    /**
     * The type of the operation: {@code query}, {@code mutation} or {@code subscription}.
     */
    public static final String OPERATION_TYPE = "graphql.operation.type";

    private GraphQLClientAttributes() {
    }
}
