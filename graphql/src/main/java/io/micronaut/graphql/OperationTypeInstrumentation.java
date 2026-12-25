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
import graphql.GraphQLContext;
import graphql.GraphqlErrorBuilder;
import graphql.execution.AbortExecutionException;
import graphql.execution.DataFetcherResult;
import graphql.execution.ExecutionContext;
import graphql.execution.SubscriptionExecutionStrategy;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimpleInstrumentationContext;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.language.OperationDefinition;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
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
 * <p>It also records the environments of the fields whose data fetchers fail, for the
 * {@link GraphQLError} methods that take them, when the execution's context holds
 * {@link FetchEnvironments}, and registers the pending values of the data fetchers with the
 * execution's {@link InFlightFetches}, which cancelling the execution cancels. Each event of a
 * subscription starts with empty caches in the data loaders of the {@link DataLoaderRegistrar}
 * beans, or with loaders of its own while another event is being executed. Their batch functions
 * run in the propagated context of the operation.</p>
 *
 * <p>The events of a subscription keep the order of its source, unless the execution's context
 * already says otherwise.</p>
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
        if (operation == OperationDefinition.Operation.SUBSCRIPTION) {
            // GraphQL Java gives an event when its fields complete, and so out of order when they do
            // not complete in the order of the source, unless told to keep it; the application may
            // have decided otherwise
            executionContext.getGraphQLContext().computeIfAbsent(SubscriptionExecutionStrategy.KEEP_SUBSCRIPTION_EVENTS_ORDERED, key -> true);
        }
        return super.beginExecuteOperation(parameters, state);
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginFieldCompletion(
            InstrumentationFieldCompleteParameters parameters,
            @Nullable InstrumentationState state) {
        ExecutionContext event = parameters.getExecutionContext();
        // Each event of a subscription completes its root field once. beginSubscribedFieldEvent is
        // given the execution context of the operation, not that of the event, which its fields have
        if (event.isSubscriptionOperation() && parameters.getExecutionStrategyParameters().getPath().getLevel() == 1) {
            // the events of a subscription are executed with the same data loaders, whose caches
            // would give a later event the values that an earlier one loaded
            RegistrarDataLoaders loaders = event.getGraphQLContext().get(RegistrarDataLoaders.KEY);
            if (loaders != null) {
                loaders.beginEvent(event);
                return SimpleInstrumentationContext.whenCompleted((result, failure) -> loaders.endEvent(event));
            }
        }
        return super.beginFieldCompletion(parameters, state);
    }

    @Override
    public @Nullable InstrumentationState createState(InstrumentationCreateStateParameters parameters) {
        // looked up once for the execution, not for each field
        GraphQLContext context = parameters.getExecutionInput().getGraphQLContext();
        FetchEnvironments environments = context.get(FetchEnvironments.KEY);
        InFlightFetches fetches = context.get(InFlightFetches.KEY);
        RegistrarDataLoaders loaders = context.get(RegistrarDataLoaders.KEY);
        if (loaders != null) {
            loaders.start(context.get(PropagatedContext.class));
        }
        return environments == null && fetches == null ? null : new FetchState(environments, fetches);
    }

    @Override
    public @Nullable FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters,
                                                                           @Nullable InstrumentationState state) {
        FetchEnvironments environments = state instanceof FetchState fetchState ? fetchState.environments() : null;
        if (environments != null) {
            return new RecordingContext(environments, parameters.getEnvironment());
        }
        return super.beginFieldFetching(parameters, state);
    }

    @Override
    public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters,
                                                @Nullable InstrumentationState state) {
        // a trivial data fetcher, such as one that reads a property, does no I/O and is left as it
        // is: a light one then still spares GraphQL Java making its environment
        InFlightFetches fetches = state instanceof FetchState fetchState ? fetchState.fetches() : null;
        DataFetcher<?> fetcher = parameters.isTrivialDataFetcher() ? dataFetcher
                : withEventLoaders(dataFetcher, parameters.getExecutionContext());
        if (fetches != null && !parameters.isTrivialDataFetcher()) {
            boolean convertPublishers = !parameters.getExecutionContext().isSubscriptionOperation();
            return environment -> fetches.track(fetcher.get(environment), convertPublishers);
        }
        return fetcher;
    }

    /**
     * @return a data fetcher that sees the data loaders of the event of a subscription, if it has its own
     */
    private static DataFetcher<?> withEventLoaders(DataFetcher<?> dataFetcher, ExecutionContext executionContext) {
        if (!executionContext.isSubscriptionOperation()) {
            return dataFetcher;
        }
        RegistrarDataLoaders loaders = executionContext.getGraphQLContext().get(RegistrarDataLoaders.KEY);
        RegistrarDataLoaders.EventDataLoaders own = loaders == null ? null : loaders.eventLoaders(executionContext);
        return own == null ? dataFetcher : environment -> dataFetcher.get(own.environment(environment));
    }

    /**
     * What the execution records: the environments of the fields that fail, and the pending values.
     *
     * @param environments the environments to record, if any
     * @param fetches      the pending values, if they are registered
     */
    private record FetchState(@Nullable FetchEnvironments environments,
                              @Nullable InFlightFetches fetches) implements InstrumentationState {
    }

    /**
     * Records the environment of a field whose data fetcher failed.
     */
    private static final class RecordingContext implements FieldFetchingInstrumentationContext {
        private final FetchEnvironments environments;
        private final DataFetchingEnvironment environment;

        RecordingContext(FetchEnvironments environments, DataFetchingEnvironment environment) {
            this.environments = environments;
            this.environment = environment;
        }

        @Override
        public void onDispatched() {
            // only the errors of the field are recorded
        }

        @Override
        public void onCompleted(@Nullable Object result, @Nullable Throwable t) {
            // GraphQL Java has turned the failure into an error by the time it calls onExceptionHandled
        }

        @Override
        public void onExceptionHandled(DataFetcherResult<Object> result) {
            environments.record(result.getErrors(), environment);
        }
    }
}
