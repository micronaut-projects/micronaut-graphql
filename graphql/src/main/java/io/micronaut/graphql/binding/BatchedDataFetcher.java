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
package io.micronaut.graphql.binding;

import graphql.ExceptionWhileDataFetching;
import graphql.GraphQLContext;
import graphql.execution.DataFetcherResult;
import graphql.language.OperationDefinition;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.InFlightFetches;
import io.micronaut.graphql.OperationContextProvider;
import io.micronaut.graphql.OperationPropagatedContext;
import io.micronaut.graphql.StreamErrors;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.http.HttpRequest;
import org.dataloader.BatchLoaderEnvironment;
import org.dataloader.BatchLoaderWithContext;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderOptions;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.MappedBatchLoaderWithContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The data fetcher of a field that a {@link Batched} method resolves. Each request gets a
 * {@link DataLoader} for the field the first time the field is fetched, so the method is
 * called once for all the objects of a level of the response. In a subscription, the objects
 * are cached only until their values are loaded, so that each event loads its own.
 *
 * @since 6.0.0
 */
final class BatchedDataFetcher implements DataFetcher<CompletableFuture<Object>> {

    private final String key;
    private final ResolverMethod method;
    private final BatchBinder[] binders;
    private final boolean mapped;
    private final boolean sourceIsSet;
    private final DataLoaderOptions baseOptions;
    private final @Nullable ConversionService formatter;
    private final @Nullable BatchPartialResults partialResults;

    /**
     * @param key            the key of the data loader, the type and field name
     * @param method         the batch method
     * @param converter      converts the values of a method with {@code @Format}
     * @param partialResults reads the values of a method that fails, or {@code null} if no
     *                       exception has any
     */
    BatchedDataFetcher(String key, ResolverMethod method, InputConverter converter, @Nullable BatchPartialResults partialResults) {
        this.key = key;
        this.method = method;
        this.partialResults = partialResults;
        // the value of each object of a method with @Format is formatted into a string, as a
        // field that is not batched formats it
        this.formatter = FormattedValues.isFormatted(method.method().getAnnotationMetadata())
                ? converter.conversionService() : null;
        Argument<?>[] arguments = method.method().getArguments();
        this.binders = new BatchBinder[arguments.length];
        boolean isSet = false;
        for (int i = 0; i < arguments.length; i++) {
            if (arguments[i].getAnnotationMetadata().hasAnnotation(Source.class)
                    && Set.class.isAssignableFrom(arguments[i].getType())) {
                isSet = true;
            }
            binders[i] = binder(arguments[i]);
        }
        this.sourceIsSet = isSet;
        this.mapped = Map.class.isAssignableFrom(valueType(method));
        int maxBatchSize = method.method().intValue(Batched.class, "maxBatchSize").orElse(0);
        this.baseOptions = maxBatchSize > 0
                ? DataLoaderOptions.newOptions().setMaxBatchSize(maxBatchSize).build()
                : DataLoaderOptions.newOptions().build();
    }

    @Override
    public CompletableFuture<Object> get(DataFetchingEnvironment environment) {
        DataLoaderRegistry registry = environment.getDataLoaderRegistry();
        GraphQLContext graphQLContext = environment.getGraphQlContext();
        GraphQLRequest request = graphQLContext.get(GraphQLRequest.class);
        registry.computeIfAbsent(key, name -> dataLoader(name, request, graphQLContext));
        // loaded through the environment, so that GraphQL Java sees the load in each of its dispatch modes
        DataLoader<Object, Object> loader = environment.getDataLoader(key);
        Object source = environment.getSource();
        CompletableFuture<Object> value = loader.load(source);
        if (partialResults != null) {
            value = value.thenApply(result -> result instanceof PartialValue partial ? partial.fetched(environment) : result);
        }
        if (formatter != null) {
            value = value.thenApply(this::format);
        }
        OperationDefinition operation = environment.getOperationDefinition();
        if (operation == null || operation.getOperation() != OperationDefinition.Operation.SUBSCRIPTION) {
            return value;
        }
        // The events of a subscription have data loaders of their own, unless the application
        // replaces the registry of the operation. GraphQL Java then executes each event with the
        // same data loader, whose cache would hold the objects of every event for as long as the subscription lasts, and
        // give a later event the value an equal object had in an earlier one: an object is
        // cached only until its value is loaded, so the objects of one level of an event are
        // still loaded at once
        return value.whenComplete((result, error) -> loader.clear(source));
    }

    @SuppressWarnings("unchecked")
    private DataLoader<?, ?> dataLoader(String name, @Nullable GraphQLRequest request, GraphQLContext graphQLContext) {
        DataLoaderOptions options = DataLoaderOptions.newOptions(baseOptions)
                .setBatchLoaderContextProvider(new OperationContextProvider(graphQLContext))
                .build();
        // a batch is dispatched on whichever thread completes the last object of a level
        PropagatedContext propagatedContext = graphQLContext.get(PropagatedContext.class);
        if (mapped) {
            MappedBatchLoaderWithContext<Object, Object> loader = (keys, environment) ->
                    (CompletionStage<Map<Object, Object>>) (CompletionStage<?>) load(
                            sourceIsSet ? keys : new ArrayList<>(keys), environment, request, graphQLContext, propagatedContext);
            return DataLoaderFactory.newMappedDataLoader(name, loader, options);
        }
        BatchLoaderWithContext<Object, Object> loader = (keys, environment) ->
                (CompletionStage<List<Object>>) (CompletionStage<?>) load(keys, environment, request, graphQLContext, propagatedContext);
        return DataLoaderFactory.newDataLoader(name, loader, options);
    }

    private CompletionStage<?> load(Collection<?> keys, BatchLoaderEnvironment environment, @Nullable GraphQLRequest request,
                                    GraphQLContext graphQLContext, @Nullable PropagatedContext propagatedContext) {
        Object[] arguments = new Object[binders.length];
        Object result;
        try {
            for (int i = 0; i < binders.length; i++) {
                arguments[i] = binders[i].bind(keys, environment, request);
            }
            result = method.invoke(arguments, ResolverMethod.ResultAdapter.batch(method.singleValued()), propagatedContext);
        } catch (Throwable e) {
            Object partial = partialValues(e, keys, propagatedContext);
            if (partial != null) {
                return CompletableFuture.completedFuture(partial);
            }
            // DataLoader expects a failed future rather than a synchronous exception or Error from load
            return CompletableFuture.failedFuture(e);
        }
        // cancelling the values that the fields loaded does not reach the result, of which the
        // data loader holds a dependent stage: it is cancelled when the operation is cancelled
        InFlightFetches.register(graphQLContext, result);
        return result instanceof CompletionStage<?> stage ? values(stage, keys, propagatedContext) : CompletableFuture.completedFuture(values(result, keys));
    }

    private CompletionStage<Object> values(CompletionStage<?> stage, Collection<?> keys, @Nullable PropagatedContext propagatedContext) {
        CompletionStage<Object> values = stage.thenApply(result -> values(result, keys));
        return partialResults == null ? values : values.exceptionally(e -> {
            Object partial = partialValues(e, keys, propagatedContext);
            if (partial == null) {
                throw e instanceof CompletionException completion ? completion : new CompletionException(e);
            }
            return partial;
        });
    }

    /**
     * @return the result of the method as the data loader takes it
     */
    private Object values(@Nullable Object result, Collection<?> keys) {
        if (mapped) {
            return result == null ? Map.of() : result;
        }
        return normalizePositional(result, keys);
    }

    /**
     * Gives each object of a batch whose method failed its own of the values that the exception
     * has. The exception is reported once, by the first field that gets its value, as that of a
     * method that is not batched is; when the values are not those of the objects, such as a list
     * of another size, each field reports it, without a value.
     *
     * @return the values as the data loader takes them, or {@code null} if the exception has none
     */
    private @Nullable Object partialValues(Throwable e, Collection<?> keys, @Nullable PropagatedContext propagatedContext) {
        Throwable failure = StreamErrors.unwrap(e);
        // read in the context of the operation, which the thread that fails the batch need not have
        Object results = partialResults == null ? null
                : OperationPropagatedContext.call(propagatedContext, () -> partialResults.read(failure));
        if (results == null) {
            return null;
        }
        List<?> positional = positional(results, keys);
        AtomicBoolean reported = positional == null ? null : new AtomicBoolean();
        List<Object> values = new ArrayList<>(keys.size());
        for (int i = 0; i < keys.size(); i++) {
            values.add(new PartialValue(positional == null ? null : positional.get(i), failure, reported));
        }
        if (!mapped) {
            return values;
        }
        Map<Object, Object> valuesByObject = LinkedHashMap.newLinkedHashMap(keys.size());
        Iterator<Object> value = values.iterator();
        for (Object source : keys) {
            valuesByObject.put(source, value.next());
        }
        return valuesByObject;
    }

    /**
     * @return a value for each object, in order, or {@code null} if the values are not those of the
     * objects
     */
    private static @Nullable List<?> positional(Object results, Collection<?> keys) {
        if (results instanceof Map<?, ?> map) {
            return positional(map, keys);
        }
        return results instanceof List<?> list && list.size() == keys.size() ? list : null;
    }

    private static List<@Nullable Object> positional(Map<?, ?> values, Collection<?> keys) {
        List<@Nullable Object> positional = new ArrayList<>(keys.size());
        for (Object key : keys) {
            positional.add(values.get(key));
        }
        return positional;
    }

    private @Nullable Object format(@Nullable Object value) {
        if (value instanceof DataFetcherResult<?> fetcherResult) {
            return fetcherResult.map(data -> FormattedValues.format(data, method.method().getAnnotationMetadata(), formatter));
        }
        return FormattedValues.format(value, method.method().getAnnotationMetadata(), formatter);
    }

    private static Object normalizePositional(@Nullable Object result, Collection<?> keys) {
        if (result == null) {
            return Collections.nCopies(keys.size(), null);
        }
        if (result instanceof Map<?, ?> map) {
            // the declared result does not say that it is a map, such as that of a class of its own
            // that extends CompletableFuture<Map<Book, String>>: the values are looked up by each
            // object, as a mapped data loader does
            return positional(map, keys);
        }
        if (result instanceof List<?> list && list.isEmpty() && !keys.isEmpty()) {
            return Collections.nCopies(keys.size(), null);
        }
        return result;
    }

    /**
     * @param method a batch method
     * @return the type of the values the method gives, past any async or reactive wrapper, or
     * {@code Object} if the wrapper is a class that does not declare it as its own type argument
     */
    static Class<?> valueType(ResolverMethod method) {
        Argument<?> returnType = ResolverMethod.declaredResultArgument(method.method());
        if (method.singleValued()) {
            // the whole batch, later
            return returnType.getFirstTypeVariable().<Class<?>>map(Argument::getType).orElse(Object.class);
        }
        if (returnType.isAsyncOrReactive()) {
            // a stream of the value of each object, in order
            return List.class;
        }
        return returnType.getType();
    }

    private static BatchBinder binder(Argument<?> argument) {
        Class<?> type = argument.getType();
        if (argument.getAnnotationMetadata().hasAnnotation(Source.class)) {
            return Set.class.isAssignableFrom(type) ? BatchedDataFetcher::bindSet : (keys, environment, request) -> keys;
        }
        // an explicit @Argument is an argument of the field, whatever its type
        if (argument.getAnnotationMetadata().hasAnnotation(io.micronaut.graphql.annotation.Argument.class)) {
            throw new IllegalStateException("A @Batched method takes no field arguments, so its parameter " + argument.getName()
                    + " cannot have @Argument");
        }
        if (type.getName().equals(KotlinSupport.CONTINUATION)) {
            return (keys, environment, request) -> null;
        }
        if (type == BatchLoaderEnvironment.class) {
            return (keys, environment, request) -> environment;
        }
        BatchBinder binder = requestBinder(argument);
        if (binder != null) {
            return binder;
        }
        throw new IllegalStateException("A @Batched method can take only its @Source list, a GraphQLRequest, a Locale, an HttpRequest,"
                + " an Authentication or other Principal, or a BatchLoaderEnvironment, not the parameter " + argument.getName());
    }

    private static Object bindSet(Collection<?> keys, BatchLoaderEnvironment environment, @Nullable GraphQLRequest request) {
        return keys instanceof LinkedHashSet<?> set ? set : new LinkedHashSet<>(keys);
    }

    private static @Nullable BatchBinder requestBinder(Argument<?> argument) {
        Class<?> type = argument.getType();
        if (type == GraphQLRequest.class) {
            return (keys, environment, request) -> request;
        }
        if (type == Locale.class) {
            return (keys, environment, request) -> request == null ? null : request.getLocale();
        }
        if (HttpRequest.class.isAssignableFrom(type)) {
            return (keys, environment, request) -> httpRequest(environment, request);
        }
        PrincipalBinding principal = PrincipalBinding.of(argument);
        if (principal != null) {
            return (keys, environment, request) -> environment.getContext() instanceof GraphQLContext context
                    ? principal.bind(context) : principal.bind(httpRequest(environment, request));
        }
        return null;
    }

    /**
     * @return the HTTP request, as a resolver method that is not batched sees it
     */
    private static @Nullable HttpRequest<?> httpRequest(BatchLoaderEnvironment environment, @Nullable GraphQLRequest request) {
        if (environment.getContext() instanceof GraphQLContext context) {
            return PrincipalBinding.httpRequest(context);
        }
        return request == null ? null : request.getHttpRequest();
    }

    /**
     * The value of an object of a batch whose method failed.
     *
     * @param value    the value that the exception has for the object
     * @param failure  the exception
     * @param reported whether a field has reported the exception, for all the objects of the batch,
     *                 or {@code null} if each field reports it
     */
    private record PartialValue(@Nullable Object value, Throwable failure, @Nullable AtomicBoolean reported) {

        @Nullable Object fetched(DataFetchingEnvironment environment) {
            if (reported != null && !reported.compareAndSet(false, true)) {
                return value;
            }
            return DataFetcherResult.newResult()
                    .data(value)
                    .error(new ExceptionWhileDataFetching(environment.getExecutionStepInfo().getPath(), failure,
                            environment.getField().getSourceLocation()))
                    .build();
        }
    }

    /**
     * Binds a parameter of a batch method.
     */
    @FunctionalInterface
    private interface BatchBinder {
        @Nullable Object bind(Collection<?> keys, BatchLoaderEnvironment environment, @Nullable GraphQLRequest request);
    }
}
