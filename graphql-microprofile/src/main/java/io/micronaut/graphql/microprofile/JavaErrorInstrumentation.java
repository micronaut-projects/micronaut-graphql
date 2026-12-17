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
import graphql.ExecutionResult;
import graphql.GraphQLError;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * Fails the execution of an operation with a {@link java.lang.Error}, such as an
 * {@link OutOfMemoryError}, that a resolver threw or completed its result with, as MicroProfile
 * GraphQL does, rather than report it as an error of its field: the request is then answered with
 * status {@code 500}, whatever {@code graphql.http.legacy-status-codes} says, and with the default
 * error message.
 *
 * @since 6.0.0
 */
@Singleton
@Internal
@Requires(classes = Instrumentation.class)
final class JavaErrorInstrumentation implements Instrumentation {

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult executionResult,
                                                                        InstrumentationExecutionParameters parameters,
                                                                        @Nullable InstrumentationState state) {
        for (GraphQLError error : executionResult.getErrors()) {
            if (error instanceof ExceptionWhileDataFetching fetchError && unwrap(fetchError.getException()) instanceof Error javaError) {
                return CompletableFuture.failedFuture(javaError);
            }
        }
        return CompletableFuture.completedFuture(executionResult);
    }

    private static @Nullable Throwable unwrap(@Nullable Throwable error) {
        Throwable cause = error;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }
}
