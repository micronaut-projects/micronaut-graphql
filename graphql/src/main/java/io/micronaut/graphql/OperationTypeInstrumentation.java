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

import graphql.ExecutionResult;
import graphql.GraphqlErrorBuilder;
import graphql.execution.AbortExecutionException;
import graphql.execution.ExecutionContext;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.language.OperationDefinition;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Refuses to execute an operation whose type the request does not allow, such as a mutation
 * sent over {@code GET}. The check is made on the operation GraphQL Java has selected for
 * execution, after any {@link GraphQLExecutionInputCustomizer} and persisted document provider
 * have run, so it holds whatever document the request text turns into.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 * @see GraphQLRequest#getAllowedOperations()
 */
@Internal
final class OperationTypeInstrumentation extends SimplePerformantInstrumentation {

    /**
     * The {@link graphql.GraphQLContext} key under which the allowed operation types are stored.
     */
    static final String ALLOWED_OPERATIONS_KEY = OperationTypeInstrumentation.class.getName() + ".allowedOperations";

    private static final OperationTypeInstrumentation INSTANCE = new OperationTypeInstrumentation();

    private OperationTypeInstrumentation() {
    }

    /**
     * Adds the check to an instrumentation.
     *
     * @param instrumentation the instrumentation of a {@link graphql.GraphQL} instance
     * @return an instrumentation that makes the check, then delegates
     */
    static Instrumentation apply(@Nullable Instrumentation instrumentation) {
        if (instrumentation == null || instrumentation == SimplePerformantInstrumentation.INSTANCE) {
            return INSTANCE;
        }
        if (instrumentation == INSTANCE
                || instrumentation instanceof ChainedInstrumentation chained && chained.getInstrumentations().contains(INSTANCE)) {
            return instrumentation;
        }
        return new ChainedInstrumentation(List.of(INSTANCE, instrumentation));
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecuteOperation(
            InstrumentationExecuteOperationParameters parameters,
            @Nullable InstrumentationState state) {
        ExecutionContext executionContext = parameters.getExecutionContext();
        Set<OperationDefinition.Operation> allowed = executionContext.getGraphQLContext().get(ALLOWED_OPERATIONS_KEY);
        OperationDefinition.Operation operation = executionContext.getOperationDefinition().getOperation();
        if (allowed != null && !allowed.contains(operation)) {
            throw new AbortExecutionException(List.of(GraphqlErrorBuilder.newError()
                    .message("This request cannot execute a " + operation.name().toLowerCase(Locale.ROOT) + " operation")
                    .errorType(GraphQLErrorType.OPERATION_NOT_ALLOWED)
                    .build()));
        }
        return super.beginExecuteOperation(parameters, state);
    }
}
