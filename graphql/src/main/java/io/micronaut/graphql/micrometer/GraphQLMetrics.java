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
     * The timer of operations, tagged with {@value #OPERATION_TAG} and {@value #OUTCOME_TAG}.
     */
    public static final String REQUEST = "graphql.request";

    /**
     * The timer of the data fetchers of fields, tagged with {@value #FIELD_TAG} and
     * {@value #OUTCOME_TAG}. Fields resolved by trivial property fetchers are not timed.
     */
    public static final String DATA_FETCHER = "graphql.datafetcher";

    /**
     * The timer of the batch loads of data loaders, tagged with {@value #LOADER_TAG} and
     * {@value #OUTCOME_TAG}.
     */
    public static final String DATA_LOADER = "graphql.dataloader";

    /**
     * The summary of the number of keys of the batches of data loaders, tagged with {@value #LOADER_TAG}.
     */
    public static final String DATA_LOADER_BATCH_SIZE = "graphql.dataloader.batch.size";

    /**
     * The operation type: {@code query}, {@code mutation}, {@code subscription}, or
     * {@code unknown} for a document that does not parse or validate.
     */
    public static final String OPERATION_TAG = "operation";

    /**
     * The schema coordinate of a field, such as {@code Query.books}.
     */
    public static final String FIELD_TAG = "field";

    /**
     * The name of a data loader.
     */
    public static final String LOADER_TAG = "loader";

    /**
     * The outcome: {@value #SUCCESS}, {@value #PARTIAL}, {@value #REQUEST_ERROR},
     * {@value #INTERNAL_ERROR} or {@value #ERROR}.
     */
    public static final String OUTCOME_TAG = "outcome";

    /**
     * No error.
     */
    public static final String SUCCESS = "SUCCESS";

    /**
     * An operation with data and errors.
     */
    public static final String PARTIAL = "PARTIAL";

    /**
     * An operation without data, such as one whose document does not validate.
     */
    public static final String REQUEST_ERROR = "REQUEST_ERROR";

    /**
     * An operation that failed with an exception.
     */
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    /**
     * A data fetcher or a batch load that failed.
     */
    public static final String ERROR = "ERROR";

    private GraphQLMetrics() {
    }
}
