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
import graphql.execution.ExecutionStepInfo;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.language.SourceLocation;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import io.micronaut.context.exceptions.ConfigurationException;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Times out the pending value of a field: the field is answered with an error, and the rest of the
 * operation goes on. Added to the {@code GraphQL} bean only when a field timeout is configured.
 */
final class FieldTimeoutInstrumentation extends SimplePerformantInstrumentation {

    private static final String KEY = GraphQLExecutionConfiguration.PREFIX + ".field-timeouts";

    private final TimeoutSweeper sweeper;
    private final @Nullable Duration defaultTimeout;
    /**
     * The timeouts by object type and field name, so that looking one up allocates nothing.
     */
    private final Map<String, Map<String, Duration>> timeouts;

    FieldTimeoutInstrumentation(GraphQLSchema schema, TimeoutSweeper sweeper, @Nullable Duration defaultTimeout,
                                Map<String, Duration> configured) {
        this.sweeper = sweeper;
        this.defaultTimeout = defaultTimeout;
        this.timeouts = timeouts(schema, configured);
    }

    /**
     * Resolves the configured coordinates to fields of object types. A coordinate of an interface
     * stands for the field of each type that implements it, unless the type has its own.
     */
    private static Map<String, Map<String, Duration>> timeouts(GraphQLSchema schema, Map<String, Duration> configured) {
        Map<String, Map<String, Duration>> own = new HashMap<>();
        Map<String, Map<String, Duration>> inherited = new HashMap<>();
        Set<FieldCoordinates> ambiguous = new LinkedHashSet<>();
        new TreeMap<>(configured).forEach((coordinate, timeout) -> {
            int dot = coordinate.indexOf('.');
            GraphQLType type = dot < 1 ? null : schema.getType(coordinate.substring(0, dot));
            String field = coordinate.substring(dot + 1);
            if (!(type instanceof GraphQLFieldsContainer container) || container.getFieldDefinition(field) == null) {
                throw new ConfigurationException(KEY + " names " + coordinate + ", which is no field of the schema. "
                        + "Name a field as Type.field, where Type is an object type or an interface; names are case-sensitive");
            }
            if (type == schema.getSubscriptionType()) {
                throw new ConfigurationException(KEY + " names " + coordinate + ": the root field of a subscription has no timeout");
            }
            if (type instanceof GraphQLInterfaceType interfaceType) {
                for (GraphQLObjectType implementation : schema.getImplementations(interfaceType)) {
                    Duration other = inherited.computeIfAbsent(implementation.getName(), name -> new HashMap<>())
                            .put(field, timeout);
                    if (other != null && !other.equals(timeout)) {
                        ambiguous.add(FieldCoordinates.coordinates(implementation, field));
                    }
                }
            } else {
                own.computeIfAbsent(container.getName(), name -> new HashMap<>()).put(field, timeout);
            }
        });
        for (FieldCoordinates field : ambiguous) {
            if (!own.getOrDefault(field.getTypeName(), Map.of()).containsKey(field.getFieldName())) {
                throw new ConfigurationException(KEY + " gives the interfaces of " + field.getTypeName()
                        + " different timeouts for its field " + field.getFieldName() + ": name "
                        + field.getTypeName() + "." + field.getFieldName() + " to choose one");
            }
        }
        own.forEach((type, fields) -> inherited.computeIfAbsent(type, name -> new HashMap<>()).putAll(fields));
        return inherited;
    }

    @Override
    public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters,
                                                @Nullable InstrumentationState state) {
        ExecutionStepInfo step = parameters.getExecutionStepInfo();
        // a trivial data fetcher, such as one that reads a property, does no I/O, and the root
        // field of a subscription gives the stream of events rather than a value
        if (parameters.isTrivialDataFetcher()
                || (step.getPath().getLevel() == 1 && parameters.getExecutionContext().isSubscriptionOperation())) {
            return dataFetcher;
        }
        String type = step.getObjectType().getName();
        String field = step.getFieldDefinition().getName();
        Map<String, Duration> fields = timeouts.get(type);
        Duration timeout = fields == null ? defaultTimeout : fields.getOrDefault(field, defaultTimeout);
        if (timeout == null) {
            return dataFetcher;
        }
        return environment -> {
            FieldFetch fetch = new FieldFetch();
            Object value = fetch.call(dataFetcher, environment);
            return value instanceof CompletionStage<?> stage
                    ? timed(stage, fetch, type + "." + field, timeout, environment)
                    : value;
        };
    }

    private CompletionStage<?> timed(CompletionStage<?> stage, FieldFetch fetch, String coordinate, Duration timeout,
                                     DataFetchingEnvironment environment) {
        CompletableFuture<?> source = stage.toCompletableFuture();
        if (source.isDone()) {
            return stage;
        }
        CompletableFuture<Object> result = new CompletableFuture<>();
        TimeoutSweeper.Entry entry = sweeper.watch(result, timeout, reason -> {
            RuntimeException failure = reason == GraphQLErrorType.TIMEOUT
                    ? new GraphQLFieldTimeoutException(coordinate, timeout)
                    : new Stopped(coordinate);
            try {
                OperationPropagatedContext.of(environment.getGraphQlContext()).propagate(() -> {
                    fetch.cancel();
                    result.completeExceptionally(failure);
                });
            } finally {
                // does nothing, unless cancelling or restoring the context failed
                result.completeExceptionally(failure);
            }
        });
        source.whenComplete((value, error) -> {
            // once the sweeper claims the field, what its value then ends with, such as the
            // cancellation of a resolver, is dropped
            if (entry.complete()) {
                entry.done();
                if (error == null) {
                    result.complete(value);
                } else {
                    result.completeExceptionally(error);
                }
            }
        });
        return result;
    }

    /**
     * The error of a field whose value was still pending when the application shut down.
     */
    private static final class Stopped extends RuntimeException implements GraphQLError {

        private Stopped(String coordinate) {
            super("The field " + coordinate + " was stopped because the application is shutting down", null, false, false);
        }

        @Override
        public @Nullable List<SourceLocation> getLocations() {
            return null;
        }

        @Override
        public ErrorClassification getErrorType() {
            return GraphQLErrorType.UNAVAILABLE;
        }
    }
}
