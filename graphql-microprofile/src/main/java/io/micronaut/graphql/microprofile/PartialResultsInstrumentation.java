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
import jakarta.inject.Singleton;
import org.eclipse.microprofile.graphql.GraphQLException;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;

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
final class PartialResultsInstrumentation implements Instrumentation {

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
                if (e.getPartialResults() == null) {
                    throw e;
                }
                return partialResults(e, environment);
            }
            if (result instanceof CompletionStage<?> stage) {
                return withPartialResults(stage, environment);
            }
            return result;
        };
    }

    private static CompletableFuture<Object> withPartialResults(CompletionStage<?> stage, DataFetchingEnvironment environment) {
        CompletableFuture<Object> future = new CompletableFuture<>();
        stage.whenComplete((value, error) -> {
            Throwable cause = unwrap(error);
            if (cause instanceof GraphQLException exception && exception.getPartialResults() != null) {
                future.complete(partialResults(exception, environment));
            } else if (error != null) {
                future.completeExceptionally(error);
            } else {
                future.complete(value);
            }
        });
        future.whenComplete((value, error) -> {
            if (error instanceof CancellationException) {
                stage.toCompletableFuture().cancel(false);
            }
        });
        return future;
    }

    private static DataFetcherResult<Object> partialResults(GraphQLException exception, DataFetchingEnvironment environment) {
        return DataFetcherResult.newResult()
            .data(exception.getPartialResults())
            .error(new ExceptionWhileDataFetching(environment.getExecutionStepInfo().getPath(), exception,
                environment.getField().getSourceLocation()))
            .build();
    }

    private static @Nullable Throwable unwrap(@Nullable Throwable error) {
        Throwable cause = error;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
