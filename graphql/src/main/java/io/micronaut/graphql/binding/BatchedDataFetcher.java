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

import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLRequest;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * The data fetcher of a field that a {@link Batched} method resolves. Each request gets a
 * {@link DataLoader} for the field the first time the field is fetched, so the method is
 * called once for all the objects of a level of the response.
 *
 * @since 6.0.0
 */
final class BatchedDataFetcher implements DataFetcher<CompletableFuture<Object>> {

    private final String key;
    private final ResolverMethod method;
    private final BatchBinder[] binders;
    private final boolean mapped;
    private final DataLoaderOptions options;

    /**
     * @param key    the key of the data loader, the type and field name
     * @param method the batch method
     */
    BatchedDataFetcher(String key, ResolverMethod method) {
        this.key = key;
        this.method = method;
        Argument<?>[] arguments = method.method().getArguments();
        this.binders = new BatchBinder[arguments.length];
        for (int i = 0; i < arguments.length; i++) {
            binders[i] = binder(arguments[i]);
        }
        this.mapped = Map.class.isAssignableFrom(valueType(method));
        int maxBatchSize = method.method().intValue(Batched.class, "maxBatchSize").orElse(0);
        this.options = maxBatchSize > 0
                ? DataLoaderOptions.newOptions().setMaxBatchSize(maxBatchSize).build()
                : DataLoaderOptions.newOptions().build();
    }

    @Override
    public CompletableFuture<Object> get(DataFetchingEnvironment environment) {
        DataLoaderRegistry registry = environment.getDataLoaderRegistry();
        GraphQLRequest request = environment.getGraphQlContext().get(GraphQLRequest.class);
        DataLoader<Object, Object> loader = registry.computeIfAbsent(key, name -> dataLoader(name, request));
        return loader.load(environment.getSource());
    }

    @SuppressWarnings("unchecked")
    private DataLoader<?, ?> dataLoader(String name, @Nullable GraphQLRequest request) {
        if (mapped) {
            MappedBatchLoaderWithContext<Object, Object> loader = (keys, environment) ->
                    (CompletionStage<Map<Object, Object>>) (CompletionStage<?>) load(new ArrayList<>(keys), environment, request);
            return DataLoaderFactory.newMappedDataLoader(name, loader, options);
        }
        BatchLoaderWithContext<Object, Object> loader = (keys, environment) ->
                (CompletionStage<List<Object>>) (CompletionStage<?>) load(keys, environment, request);
        return DataLoaderFactory.newDataLoader(name, loader, options);
    }

    private CompletionStage<?> load(List<Object> keys, BatchLoaderEnvironment environment, @Nullable GraphQLRequest request) {
        Object[] arguments = new Object[binders.length];
        for (int i = 0; i < binders.length; i++) {
            arguments[i] = binders[i].bind(keys, environment, request);
        }
        Object result = method.invoke(arguments, ResolverMethod.ResultAdapter.batch(method.singleValued()));
        if (result instanceof CompletionStage<?> stage) {
            return stage;
        }
        return CompletableFuture.completedFuture(result == null ? (mapped ? Map.of() : List.of()) : result);
    }

    /**
     * @param method a batch method
     * @return the type of the values the method gives, past any async or reactive wrapper
     */
    static Class<?> valueType(ResolverMethod method) {
        Argument<?> returnType = method.method().getReturnType().asArgument();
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
            if (Set.class.isAssignableFrom(type)) {
                return (keys, environment, request) -> new LinkedHashSet<>(keys);
            }
            return (keys, environment, request) -> keys;
        }
        if (type.getName().equals(KotlinSupport.CONTINUATION)) {
            return (keys, environment, request) -> null;
        }
        if (type == BatchLoaderEnvironment.class) {
            return (keys, environment, request) -> environment;
        }
        if (type == GraphQLRequest.class) {
            return (keys, environment, request) -> request;
        }
        if (type == Locale.class) {
            return (keys, environment, request) -> request == null ? null : request.getLocale();
        }
        if (HttpRequest.class.isAssignableFrom(type)) {
            return (keys, environment, request) -> request == null ? null : request.getHttpRequest();
        }
        throw new IllegalStateException("A @Batched method can take only its @Source list, a GraphQLRequest, a Locale, an HttpRequest"
                + " or a BatchLoaderEnvironment, not the parameter " + argument.getName());
    }

    /**
     * Binds a parameter of a batch method.
     */
    @FunctionalInterface
    private interface BatchBinder {
        @Nullable Object bind(List<Object> keys, BatchLoaderEnvironment environment, @Nullable GraphQLRequest request);
    }
}
