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
package io.micronaut.graphql.microprofile;

import graphql.ExceptionWhileDataFetching;
import graphql.execution.DataFetcherResult;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.graphql.OperationPropagatedContext;
import io.micronaut.graphql.StreamErrors;
import io.micronaut.graphql.binding.BatchPartialResults;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.graphql.GraphQLException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Returns the partial results of a {@link GraphQLException} of MicroProfile GraphQL, thrown by a
 * resolver or completing its result, as the value of its field, with the error of the exception,
 * as MicroProfile GraphQL does.
 *
 * @since 6.0.0
 */
@Singleton
@Internal
@Requires(classes = {GraphQLException.class, Instrumentation.class})
final class PartialResultsInstrumentation implements Instrumentation, BatchPartialResults {

    private static final Logger LOG = LoggerFactory.getLogger(PartialResultsInstrumentation.class);

    @Override
    public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters,
                                                @Nullable InstrumentationState state) {
        if (parameters.isTrivialDataFetcher()) {
            return dataFetcher;
        }
        return environment -> {
            Object result;
            try {
                result = dataFetcher.get(environment);
            } catch (GraphQLException e) {
                DataFetcherResult<Object> partial = partialResults(e, environment);
                if (partial == null) {
                    throw e;
                }
                return partial;
            }
            if (result instanceof CompletionStage<?> stage) {
                return withPartialResults(stage, environment);
            }
            return result;
        };
    }

    private CompletableFuture<Object> withPartialResults(CompletionStage<?> stage, DataFetchingEnvironment environment) {
        CompletableFuture<Object> future = new CompletableFuture<>();
        stage.whenComplete((value, error) -> {
            if (error == null) {
                future.complete(value);
                return;
            }
            try {
                DataFetcherResult<Object> partial = partialResults(error, environment);
                if (partial != null) {
                    future.complete(partial);
                } else {
                    future.completeExceptionally(error);
                }
            } catch (Throwable e) {
                // what this throws reaches no one, and the field would wait for its value
                future.completeExceptionally(e);
            }
        });
        future.whenComplete((value, error) -> {
            if (error instanceof CancellationException) {
                stage.toCompletableFuture().cancel(false);
            }
        });
        return future;
    }

    /**
     * Reads the partial results of an exception in the context of the operation, which the thread that
     * fails the field need not have: a subclass of {@link GraphQLException} may look them up only now.
     *
     * @return the partial results of an exception, with its error, or {@code null} if it has none
     */
    private @Nullable DataFetcherResult<Object> partialResults(Throwable exception, DataFetchingEnvironment environment) {
        return OperationPropagatedContext.call(environment.getGraphQlContext().<PropagatedContext>get(PropagatedContext.class),
            () -> readPartialResults(exception, environment));
    }

    private @Nullable DataFetcherResult<Object> readPartialResults(Throwable exception, DataFetchingEnvironment environment) {
        Object partialResults = read(exception);
        if (partialResults == null) {
            return null;
        }
        return DataFetcherResult.newResult()
            .data(partialResults)
            .error(new ExceptionWhileDataFetching(environment.getExecutionStepInfo().getPath(), StreamErrors.unwrap(exception),
                environment.getField().getSourceLocation()))
            .build();
    }

    /**
     * Reads the partial results of an exception. A subclass of {@link GraphQLException} may fail to
     * give them: its field then fails with the exception itself, as one without partial results does.
     */
    @Override
    public @Nullable Object read(Throwable exception) {
        if (!(StreamErrors.unwrap(exception) instanceof GraphQLException graphQLException)) {
            return null;
        }
        try {
            return graphQLException.getPartialResults();
        } catch (Throwable e) {
            LOG.warn("The partial results of a {} could not be read", graphQLException.getClass().getName(), e);
            return null;
        }
    }
}
