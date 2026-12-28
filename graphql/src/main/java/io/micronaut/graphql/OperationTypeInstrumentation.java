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
import graphql.execution.ResultPath;
import graphql.execution.SubscriptionExecutionStrategy;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimpleInstrumentationContext;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.language.Argument;
import graphql.language.BooleanValue;
import graphql.language.Directive;
import graphql.language.DirectivesContainer;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.schema.DataFetcher;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.Value;
import graphql.language.VariableReference;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.FlowAdapters;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Flow;

/**
 * Refuses to execute an operation whose type the request does not allow, such as a mutation
 * sent over {@code GET}. The check is made on the operation GraphQL Java has selected for
 * execution, after any {@link GraphQLExecutionInputCustomizer} and persisted document provider
 * have run, so it holds whatever document the request text turns into.
 *
 * <p>It also refuses an operation that defers a fragment with {@code @defer} when the request
 * cannot receive incremental results, before anything is executed.</p>
 * <p>It also records the environments of the fields whose data fetchers fail, for the
 * {@link GraphQLError} methods that take them, when the execution's context holds
 * {@link FetchEnvironments}, and registers the pending values of the data fetchers with the
 * execution's {@link InFlightFetches}, which cancelling the execution cancels. Each event of a
 * subscription has data loaders of its own, copied from those of the {@link DataLoaderRegistrar}
 * beans, whose batch functions run in the propagated context of the operation.</p>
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

    /**
     * The {@link graphql.GraphQLContext} key that marks a request that cannot receive incremental
     * results, while incremental delivery is enabled.
     */
    static final String INCREMENTAL_NOT_ACCEPTED_KEY = OperationTypeInstrumentation.class.getName() + ".incrementalNotAccepted";

    /**
     * The {@link graphql.GraphQLContext} key under which the environment of the field of a
     * subscription is held, which an error of its source is reported with.
     */
    static final String SUBSCRIPTION_FIELD_KEY = OperationTypeInstrumentation.class.getName() + ".subscriptionField";

    /**
     * The {@link graphql.GraphQLContext} key under which the failure of the source of a
     * subscription is held, which the executor reports once the events before it are complete.
     */
    static final String SOURCE_FAILURE_KEY = OperationTypeInstrumentation.class.getName() + ".sourceFailure";

    private static final String DEFER = "defer";
    private static final String SKIP = "skip";
    private static final String INCLUDE = "include";
    private static final String IF = "if";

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
        if (Boolean.TRUE.equals(executionContext.getGraphQLContext().get(INCREMENTAL_NOT_ACCEPTED_KEY))
                && defers(executionContext.getOperationDefinition().getSelectionSet(), executionContext.getFragmentsByName(),
                        executionContext.getCoercedVariables().toMap(), new HashSet<>())) {
            throw new AbortExecutionException(List.of(GraphqlErrorBuilder.newError()
                    .message("The operation defers a fragment with @defer, and the request does not accept incremental results")
                    .errorType(GraphQLErrorType.INCREMENTAL_DELIVERY_NOT_ACCEPTED)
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
    public @Nullable ExecutionStrategyInstrumentationContext beginExecutionStrategy(InstrumentationExecutionStrategyParameters parameters,
                                                                                  @Nullable InstrumentationState state) {
        // the deferred fragments of the operation's root
        recordDeferredFragments(parameters);
        return super.beginExecutionStrategy(parameters, state);
    }

    @Override
    public @Nullable ExecuteObjectInstrumentationContext beginExecuteObject(InstrumentationExecutionStrategyParameters parameters,
                                                                          @Nullable InstrumentationState state) {
        recordDeferredFragments(parameters);
        return super.beginExecuteObject(parameters, state);
    }

    @Override
    public @Nullable FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters,
                                                                           @Nullable InstrumentationState state) {
        // the events of a subscription do not fetch its root field again
        if (parameters.getExecutionContext().isSubscriptionOperation() && parameters.getExecutionStepInfo().getPath().getLevel() == 1) {
            parameters.getExecutionContext().getGraphQLContext().put(SUBSCRIPTION_FIELD_KEY, parameters.getEnvironment());
        }
        FetchEnvironments environments = state instanceof FetchState fetchState ? fetchState.environments : null;
        if (environments != null) {
            return new RecordingContext(environments, parameters.getEnvironment());
        }
        return super.beginFieldFetching(parameters, state);
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginDeferredField(InstrumentationFieldParameters parameters,
                                                                       @Nullable InstrumentationState state) {
        if (state instanceof FetchState fetchState && fetchState.fetches != null) {
            // its data fetcher is instrumented next, on this thread
            fetchState.defer(parameters.getExecutionStepInfo().getPath());
        }
        return super.beginDeferredField(parameters, state);
    }

    @Override
    public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters,
                                                @Nullable InstrumentationState state) {
        // a trivial data fetcher, such as one that reads a property, does no I/O and is left as it
        // is: a light one then still spares GraphQL Java making its environment
        FetchState fetchState = state instanceof FetchState found ? found : null;
        InFlightFetches fetches = fetchState == null ? null : fetchState.fetches;
        if (fetches != null && fetchState.hasDeferred() && fetchState.removeDeferred(parameters.getExecutionStepInfo().getPath())) {
            return environment -> fetchDeferred(dataFetcher, environment, fetches);
        }
        // the publisher of the root field gives the events. That of a field of an event gives its value
        boolean source = fetches != null && parameters.getExecutionContext().isSubscriptionOperation()
                && parameters.getExecutionStepInfo().getPath().getLevel() == 1;
        DataFetcher<?> fetcher = dataFetcher;
        if (fetches != null && !parameters.isTrivialDataFetcher()) {
            fetcher = environment -> fetch(dataFetcher, environment, fetches, !source);
        }
        if (source) {
            // only the executor, which holds the fetches, reports the failure that is recorded
            DataFetcher<?> events = fetcher;
            GraphQLContext context = parameters.getExecutionContext().getGraphQLContext();
            return environment -> recordingFailure(events.get(environment), context);
        }
        return fetcher;
    }

    /**
     * @return what the data fetcher of a subscription gave, whose publisher records its failure, and
     * then completes: GraphQL Java passes on a failure at once, and drops the events whose fields are
     * still being fetched. A {@link VirtualMachineError} still fails it
     */
    @SuppressWarnings("unchecked")
    private static @Nullable Object recordingFailure(@Nullable Object source, GraphQLContext context) {
        if (source instanceof CompletionStage<?> stage) {
            // not thenApply, which would give the exception handler a CompletionException
            CompletableFuture<@Nullable Object> recorded = new CompletableFuture<>();
            stage.whenComplete((value, failure) -> {
                if (failure != null) {
                    recorded.completeExceptionally(failure);
                    return;
                }
                try {
                    recorded.complete(recordingFailure(value, context));
                } catch (Throwable e) {
                    // such as an element of the propagated context that cannot be restored
                    recorded.completeExceptionally(e);
                }
            });
            return recorded;
        }
        if (source instanceof DataFetcherResult<?> result) {
            return ((DataFetcherResult<Object>) result).transform(builder -> builder.data(recordingFailure(result.getData(), context)));
        }
        if (source instanceof Publisher<?> publisher) {
            // signals what the source throws, so that it is recorded too. A future may have been completed
            // on a thread with the context of another request
            return OperationPropagatedContext.call(context.get(PropagatedContext.class),
                            () -> ContextFlux.<Object>inCurrent((Publisher<Object>) publisher))
                    .onErrorResume(failure -> !(StreamErrors.unwrap(failure) instanceof VirtualMachineError), failure -> {
                        context.put(SOURCE_FAILURE_KEY, failure);
                        return Flux.empty();
                    });
        }
        // after the check for a Publisher: the adapter returns a source that is both as it is
        if (source instanceof Flow.Publisher<?> publisher) {
            return recordingFailure(FlowAdapters.toPublisher(publisher), context);
        }
        return source;
    }

    /**
     * Gives the value of a field of a deferred fragment as a future, which keeps an {@link Error}
     * that the data fetcher throws, or the type of the value as GraphQL Java then completes the
     * field. GraphQL Java catches only the exceptions of a deferred field that completes at once:
     * no one is told of an error, and the payloads never end.
     */
    private static CompletionStage<?> fetchDeferred(DataFetcher<?> dataFetcher, DataFetchingEnvironment environment,
                                                    InFlightFetches fetches) throws Exception {
        try {
            Object value = fetch(dataFetcher, environment, fetches, true);
            return value instanceof CompletionStage<?> stage ? stage : CompletableFuture.completedFuture(value);
        } catch (Error e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * Calls a data fetcher and registers its pending value. The future that a publisher is turned
     * into is the field's alone, so that a timeout of the field cancels the subscription.
     */
    private static @Nullable Object fetch(DataFetcher<?> dataFetcher, DataFetchingEnvironment environment,
                                          InFlightFetches fetches, boolean convertPublishers) throws Exception {
        Object value = dataFetcher.get(environment);
        Object tracked = fetches.track(value, convertPublishers);
        if (tracked != value && tracked instanceof CompletableFuture<?> converted) {
            FieldFetch fetch = FieldFetch.current(environment);
            if (fetch != null) {
                fetch.own(converted);
            }
        }
        return tracked;
    }

    /**
     * Records the deferred fragments of an object, when the execution has incremental support and
     * its context holds {@link DeferredFragments}.
     */
    private static void recordDeferredFragments(InstrumentationExecutionStrategyParameters parameters) {
        ExecutionContext executionContext = parameters.getExecutionContext();
        if (executionContext.hasIncrementalSupport()
                && executionContext.getGraphQLContext().get(DeferredFragments.KEY) instanceof DeferredFragments fragments) {
            fragments.found(parameters.getExecutionStrategyParameters());
        }
    }

    /**
     * @return whether a selection set, or a fragment it spreads, defers a fragment: it has a
     * {@code @defer} directive whose {@code if} argument is not {@code false}, on a selection that
     * {@code @skip} and {@code @include} do not exclude
     */
    private static boolean defers(@Nullable SelectionSet selectionSet,
                                  Map<String, FragmentDefinition> fragments,
                                  Map<String, Object> variables,
                                  Set<String> visited) {
        if (selectionSet == null) {
            return false;
        }
        for (Selection<?> selection : selectionSet.getSelections()) {
            // one that is excluded is neither executed nor deferred
            boolean executed = !(selection instanceof DirectivesContainer<?> container) || included(container.getDirectives(), variables);
            if (executed && defers(selection, fragments, variables, visited)) {
                return true;
            }
        }
        return false;
    }

    private static boolean defers(Selection<?> selection,
                                  Map<String, FragmentDefinition> fragments,
                                  Map<String, Object> variables,
                                  Set<String> visited) {
        if (selection instanceof Field field) {
            return defers(field.getSelectionSet(), fragments, variables, visited);
        }
        if (selection instanceof InlineFragment fragment) {
            return deferred(fragment.getDirectives(), variables) || defers(fragment.getSelectionSet(), fragments, variables, visited);
        }
        if (selection instanceof FragmentSpread spread) {
            if (deferred(spread.getDirectives(), variables)) {
                return true;
            }
            FragmentDefinition fragment = fragments.get(spread.getName());
            return fragment != null && visited.add(spread.getName()) && defers(fragment.getSelectionSet(), fragments, variables, visited);
        }
        return false;
    }

    private static boolean deferred(List<Directive> directives, Map<String, Object> variables) {
        for (Directive directive : directives) {
            if (DEFER.equals(directive.getName())) {
                // the argument defaults to true
                return condition(directive, variables, true);
            }
        }
        return false;
    }

    /**
     * @return whether a selection is executed: neither {@code @skip(if: true)} nor
     * {@code @include(if: false)} excludes it
     */
    private static boolean included(List<Directive> directives, Map<String, Object> variables) {
        for (Directive directive : directives) {
            if (SKIP.equals(directive.getName()) && condition(directive, variables, false)) {
                return false;
            }
            if (INCLUDE.equals(directive.getName()) && !condition(directive, variables, true)) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return the value of the {@code if} argument of a directive, a literal or a coerced
     * variable, or the given default when it has none
     */
    private static boolean condition(Directive directive, Map<String, Object> variables, boolean defaultValue) {
        Argument condition = directive.getArgument(IF);
        if (condition == null) {
            return defaultValue;
        }
        Value<?> value = condition.getValue();
        if (value instanceof BooleanValue literal) {
            return literal.isValue();
        }
        if (value instanceof VariableReference variable && variables.get(variable.getName()) instanceof Boolean given) {
            return given;
        }
        return defaultValue;
    }

    /**
     * What the execution records: the environments of the fields that fail, and the pending values.
     */
    private static final class FetchState implements InstrumentationState {
        private final @Nullable FetchEnvironments environments;
        private final @Nullable InFlightFetches fetches;
        /**
         * The fields of deferred fragments that are about to be fetched, once there are any: most
         * operations defer none.
         */
        @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
        private volatile @Nullable Set<ResultPath> deferred;

        /**
         * @param environments the environments to record, if any
         * @param fetches      the pending values, if they are registered
         */
        FetchState(@Nullable FetchEnvironments environments, @Nullable InFlightFetches fetches) {
            this.environments = environments;
            this.fetches = fetches;
        }

        void defer(ResultPath path) {
            Set<ResultPath> paths = deferred;
            if (paths == null) {
                synchronized (this) {
                    paths = deferred;
                    if (paths == null) {
                        paths = ConcurrentHashMap.newKeySet();
                        deferred = paths;
                    }
                }
            }
            paths.add(path);
        }

        /**
         * @return whether any field is about to be fetched, which spares the others making their path
         */
        boolean hasDeferred() {
            Set<ResultPath> paths = deferred;
            return paths != null && !paths.isEmpty();
        }

        boolean removeDeferred(ResultPath path) {
            Set<ResultPath> paths = deferred;
            return paths != null && paths.remove(path);
        }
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
