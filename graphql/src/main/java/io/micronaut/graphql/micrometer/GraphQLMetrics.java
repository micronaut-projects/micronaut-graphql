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
package io.micronaut.graphql.micrometer;

import io.micronaut.graphql.GraphQLConfiguration;

/**
 * The names and tags of the GraphQL meters.
 *
 * @since 6.0.0
 */
public final class GraphQLMetrics {

    /**
     * The property that turns the metrics off.
     */
    public static final String ENABLED_CONFIG = GraphQLConfiguration.PREFIX + ".metrics.enabled";

    /**
     * The timer of requests, tagged with {@value #OPERATION_TAG} and {@value #OUTCOME_TAG}.
     */
    public static final String REQUEST = "graphql.request";

    /**
     * The timer of the data fetchers of fields, tagged with {@value #FIELD_TAG},
     * {@value #FIELD_COORDINATE_TAG}, {@value #OUTCOME_TAG} and {@value #ERROR_TYPE_TAG}. Fields
     * resolved by trivial property fetchers are not timed.
     */
    public static final String DATA_FETCHER = "graphql.datafetcher";

    /**
     * The timer of the batch loads of data loaders, tagged with {@value #LOADER_TAG},
     * {@value #OUTCOME_TAG} and {@value #ERROR_TYPE_TAG}.
     */
    public static final String DATA_LOADER = "graphql.dataloader";

    /**
     * The summary of the number of keys of the batches of data loaders, tagged with {@value #LOADER_TAG}.
     */
    public static final String DATA_LOADER_BATCH_SIZE = "graphql.dataloader.batch.size";

    /**
     * The operation type: {@code query}, {@code mutation}, {@code subscription}, or
     * {@value #UNKNOWN_OPERATION} for a request whose operation was not chosen, as Spring for
     * GraphQL tags it.
     */
    public static final String OPERATION_TAG = "graphql.operation.type";

    /**
     * The name of a field, such as {@code books}, as Spring for GraphQL tags it.
     */
    public static final String FIELD_TAG = "graphql.field.name";

    /**
     * The schema coordinate of a field, such as {@code Query.books}.
     */
    public static final String FIELD_COORDINATE_TAG = "graphql.field.coordinate";

    /**
     * The name of a data loader, or {@value #UNKNOWN_LOADER}.
     */
    public static final String LOADER_TAG = "graphql.loader.name";

    /**
     * The outcome of a request: {@value #SUCCESS}, {@value #REQUEST_ERROR},
     * {@value #INTERNAL_ERROR}, {@value #TIMEOUT}, {@value #CANCELLED} or {@value #REJECTED}; of
     * a data fetcher or a batch load: {@value #SUCCESS} or {@value #ERROR}.
     */
    public static final String OUTCOME_TAG = "graphql.outcome";

    /**
     * The simple name of the class of the exception a data fetcher or a batch load failed with,
     * the classification of the error of a data fetcher that returned errors without failing,
     * or {@value #NONE}.
     */
    public static final String ERROR_TYPE_TAG = "graphql.error.type";

    /**
     * The operation type of a request whose operation was not chosen, such as one whose document
     * does not parse or validate.
     */
    public static final String UNKNOWN_OPERATION = "operation";

    /**
     * The name of a data loader that has none.
     */
    public static final String UNKNOWN_LOADER = "unknown";

    /**
     * No error.
     */
    public static final String SUCCESS = "SUCCESS";

    /**
     * A request whose result has errors, such as those of a document that does not parse or
     * validate, or of fields that failed.
     */
    public static final String REQUEST_ERROR = "REQUEST_ERROR";

    /**
     * A request that failed with an exception, or whose result has an error that hides the message
     * of one.
     */
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    /**
     * A request that did not complete within {@code graphql.execution.timeout}.
     */
    public static final String TIMEOUT = "TIMEOUT";

    /**
     * A request whose result was cancelled, for example because the client went away.
     */
    public static final String CANCELLED = "CANCELLED";

    /**
     * A request that was refused without being executed.
     */
    public static final String REJECTED = "REJECTED";

    /**
     * A data fetcher or a batch load that failed.
     */
    public static final String ERROR = "ERROR";

    /**
     * The error type of a data fetcher or a batch load that did not fail.
     */
    public static final String NONE = "NONE";

    private GraphQLMetrics() {
    }
}
