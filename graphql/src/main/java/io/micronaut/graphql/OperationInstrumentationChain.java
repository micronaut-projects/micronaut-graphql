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

import graphql.ExecutionInput;
import graphql.ExecutionResult;
import graphql.execution.ExecutionContext;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.DocumentAndVariables;
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext;
import graphql.execution.instrumentation.ExecutionStrategyInstrumentationContext;
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters;
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters;
import graphql.execution.instrumentation.parameters.InstrumentationReactiveResultsParameters;
import graphql.execution.instrumentation.parameters.InstrumentationValidationParameters;
import graphql.language.Document;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLSchema;
import graphql.validation.ValidationError;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Chains the instrumentations of a {@code GraphQL} bean with those that follow them for the limits
 * and the document cache, which take part in an operation as a whole and never in a field of it.
 * A field therefore calls the former only: {@link ChainedInstrumentation} calls each of its
 * instrumentations several times for every field, which for a list of objects is most of what
 * executing the operation costs, though they have nothing to do there. The timeouts of fields
 * take part in a field through its data fetcher alone, which the chain calls them for, so that they
 * add no other call to a field.
 *
 * <p>As the outermost instrumentation it also gives the former, and the data fetchers, the
 * environment of a field with the data loaders of the event of a subscription that the field is
 * part of, so that all of them see the same registry.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
final class OperationInstrumentationChain extends ChainedInstrumentation {

    private final Instrumentation fields;
    private final @Nullable FieldTimeoutInstrumentation timeouts;
    private final List<Instrumentation> flattened;

    /**
     * @param fields    the instrumentation that takes part in the fields of an operation too
     * @param following the instrumentations that follow it, none of which has a hook of a field
     */
    OperationInstrumentationChain(Instrumentation fields, List<Instrumentation> following) {
        this(fields, following, null);
    }

    /**
     * @param fields    the instrumentation that takes part in the fields of an operation too
     * @param following the instrumentations that follow it, none of which has a hook of a field
     * @param timeouts  times out fields, around the data fetchers that {@code fields} gives, or
     *                  {@code null} if no field has a timeout
     */
    OperationInstrumentationChain(Instrumentation fields, List<Instrumentation> following,
                                  @Nullable FieldTimeoutInstrumentation timeouts) {
        super(concat(concat(List.of(fields), following), optional(timeouts)));
        this.fields = fields;
        this.timeouts = timeouts;
        this.flattened = concat(concat(
            fields instanceof ChainedInstrumentation chained && isPlain(chained) ? chained.getInstrumentations() : List.of(fields),
            following), optional(timeouts));
    }

    /**
     * @param instrumentation an instrumentation
     * @return whether it is a chain that only calls its instrumentations, unlike a subclass of
     * {@link ChainedInstrumentation} of the application, which may change what they see
     */
    static boolean isPlain(Instrumentation instrumentation) {
        return instrumentation.getClass() == ChainedInstrumentation.class || instrumentation instanceof OperationInstrumentationChain;
    }

    private static List<Instrumentation> optional(@Nullable Instrumentation instrumentation) {
        return instrumentation == null ? List.of() : List.of(instrumentation);
    }

    private static List<Instrumentation> concat(List<Instrumentation> first, List<Instrumentation> second) {
        List<Instrumentation> all = new ArrayList<>(first.size() + second.size());
        all.addAll(first);
        all.addAll(second);
        return List.copyOf(all);
    }

    /**
     * @return the instrumentations in order, without the chain that the first ones may be in
     */
    @Override
    public List<Instrumentation> getInstrumentations() {
        return flattened;
    }

    private static @Nullable InstrumentationState chain(@Nullable InstrumentationState state) {
        return state instanceof State both ? both.chain : null;
    }

    private static @Nullable InstrumentationState field(@Nullable InstrumentationState state) {
        return state instanceof State both ? both.fields : null;
    }

    @Override
    public CompletableFuture<InstrumentationState> createStateAsync(InstrumentationCreateStateParameters parameters) {
        return super.createStateAsync(parameters).thenApply(chain -> {
            InstrumentationState[] own = new InstrumentationState[1];
            chainedConsume(chain, (instrumentation, state) -> {
                if (instrumentation == fields) {
                    own[0] = state;
                }
            });
            return new State(chain, own[0]);
        });
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return super.beginExecution(parameters, chain(state));
    }

    @Override
    public @Nullable InstrumentationContext<Document> beginParse(InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return super.beginParse(parameters, chain(state));
    }

    @Override
    public @Nullable InstrumentationContext<List<ValidationError>> beginValidation(InstrumentationValidationParameters parameters, @Nullable InstrumentationState state) {
        return super.beginValidation(parameters, chain(state));
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters, @Nullable InstrumentationState state) {
        return super.beginExecuteOperation(parameters, chain(state));
    }

    @Override
    public @Nullable InstrumentationContext<Void> beginReactiveResults(InstrumentationReactiveResultsParameters parameters, @Nullable InstrumentationState state) {
        return super.beginReactiveResults(parameters, chain(state));
    }

    @Override
    public @Nullable ExecutionStrategyInstrumentationContext beginExecutionStrategy(InstrumentationExecutionStrategyParameters parameters, @Nullable InstrumentationState state) {
        return super.beginExecutionStrategy(parameters, chain(state));
    }

    @Override
    public @Nullable ExecuteObjectInstrumentationContext beginExecuteObject(InstrumentationExecutionStrategyParameters parameters, @Nullable InstrumentationState state) {
        return fields.beginExecuteObject(parameters, field(state));
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginDeferredField(InstrumentationFieldParameters parameters, @Nullable InstrumentationState state) {
        return fields.beginDeferredField(parameters, field(state));
    }

    @Override
    public @Nullable InstrumentationContext<ExecutionResult> beginSubscribedFieldEvent(InstrumentationFieldParameters parameters, @Nullable InstrumentationState state) {
        return super.beginSubscribedFieldEvent(parameters, chain(state));
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, @Nullable InstrumentationState state) {
        return fields.beginFieldExecution(parameters, field(state));
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginFieldFetch(InstrumentationFieldFetchParameters parameters, @Nullable InstrumentationState state) {
        return fields.beginFieldFetch(RegistrarDataLoaders.inEvent(parameters), field(state));
    }

    @Override
    public @Nullable FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, @Nullable InstrumentationState state) {
        return fields.beginFieldFetching(RegistrarDataLoaders.inEvent(parameters), field(state));
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters, @Nullable InstrumentationState state) {
        return fields.beginFieldCompletion(parameters, field(state));
    }

    @Override
    public @Nullable InstrumentationContext<Object> beginFieldListCompletion(InstrumentationFieldCompleteParameters parameters, @Nullable InstrumentationState state) {
        return fields.beginFieldListCompletion(parameters, field(state));
    }

    @Override
    public ExecutionInput instrumentExecutionInput(ExecutionInput input, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return super.instrumentExecutionInput(input, parameters, chain(state));
    }

    @Override
    public DocumentAndVariables instrumentDocumentAndVariables(DocumentAndVariables document, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return super.instrumentDocumentAndVariables(document, parameters, chain(state));
    }

    @Override
    public GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return super.instrumentSchema(schema, parameters, chain(state));
    }

    @Override
    public ExecutionContext instrumentExecutionContext(ExecutionContext context, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return super.instrumentExecutionContext(context, parameters, chain(state));
    }

    @Override
    public DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters, @Nullable InstrumentationState state) {
        InstrumentationFieldFetchParameters inEvent = RegistrarDataLoaders.inEvent(parameters);
        DataFetcher<?> fetcher = fields.instrumentDataFetcher(dataFetcher, inEvent, field(state));
        if (inEvent != parameters) {
            fetcher = RegistrarDataLoaders.inEvent(fetcher, parameters.getExecutionContext());
        }
        return timeouts == null ? fetcher : timeouts.instrumentDataFetcher(fetcher, parameters, null);
    }

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult result, InstrumentationExecutionParameters parameters, @Nullable InstrumentationState state) {
        return super.instrumentExecutionResult(result, parameters, chain(state));
    }

    /**
     * @param chain  the state of the chain, for the hooks of an operation
     * @param fields the state of the first instrumentation, for the hooks of a field
     */
    private record State(@Nullable InstrumentationState chain, @Nullable InstrumentationState fields) implements InstrumentationState {
    }
}
