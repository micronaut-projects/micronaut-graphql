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

import graphql.GraphQLContext;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingFieldSelectionSet;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLTypeUtil;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.annotation.ContextValue;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.http.HttpRequest;
import org.dataloader.DataLoader;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;

/**
 * The data fetcher of a field that a resolver method resolves, one object at a time.
 *
 * @since 6.0.0
 */
final class ResolverDataFetcher implements DataFetcher<Object> {

    private final ResolverMethod method;
    private final ParameterBinder[] binders;
    private final boolean subscription;

    /**
     * @param method         the resolver method
     * @param converter      converts arguments
     * @param subscription   whether the method resolves a subscription field
     * @param sourceArgument whether the {@code @Source} parameter is an argument of the field, for
     *                       the root field of a method that is also a {@code @Field}
     */
    ResolverDataFetcher(ResolverMethod method, InputConverter converter, boolean subscription, boolean sourceArgument) {
        this.method = method;
        this.subscription = subscription;
        Argument<?>[] arguments = method.method().getArguments();
        this.binders = new ParameterBinder[arguments.length];
        for (int i = 0; i < arguments.length; i++) {
            binders[i] = binder(arguments[i], converter, sourceArgument);
        }
    }

    @Override
    public @Nullable Object get(DataFetchingEnvironment environment) {
        Object[] arguments = new Object[binders.length];
        for (int i = 0; i < binders.length; i++) {
            arguments[i] = binders[i].bind(environment);
        }
        ResolverMethod.ResultAdapter adapter = subscription
                ? ResolverMethod.ResultAdapter.subscription()
                : ResolverMethod.ResultAdapter.field(GraphQLTypeUtil.unwrapNonNull(environment.getFieldType()) instanceof GraphQLList,
                        method.singleValued());
        return method.invoke(arguments, adapter);
    }

    private static ParameterBinder binder(Argument<?> argument, InputConverter converter, boolean sourceArgument) {
        AnnotationMetadata annotationMetadata = argument.getAnnotationMetadata();
        Class<?> type = argument.getType();
        if (annotationMetadata.hasAnnotation(Source.class) && !sourceArgument) {
            return DataFetchingEnvironment::getSource;
        }
        if (annotationMetadata.hasAnnotation(ContextValue.class)) {
            String key = annotationMetadata.stringValue(ContextValue.class).filter(s -> !s.isEmpty()).orElse(argument.getName());
            boolean optional = type == Optional.class;
            return environment -> {
                Object value = environment.getGraphQlContext().get(key);
                return optional ? Optional.ofNullable(value) : value;
            };
        }
        ParameterBinder binder = environmentBinder(type, argument.getName());
        if (binder != null) {
            return binder;
        }
        String name = annotationMetadata.stringValue(io.micronaut.graphql.annotation.Argument.class)
                .filter(s -> !s.isEmpty())
                .orElseGet(() -> InputConverter.graphQLName(annotationMetadata, argument.getName()));
        return environment -> converter.convert(environment.containsArgument(name), environment.getArgument(name), argument);
    }

    private static @Nullable ParameterBinder environmentBinder(Class<?> type, String name) {
        if (type == DataFetchingEnvironment.class) {
            return environment -> environment;
        }
        if (type == GraphQLContext.class) {
            return DataFetchingEnvironment::getGraphQlContext;
        }
        if (type == DataFetchingFieldSelectionSet.class) {
            return DataFetchingEnvironment::getSelectionSet;
        }
        if (type == Locale.class) {
            return DataFetchingEnvironment::getLocale;
        }
        if (type == GraphQLRequest.class) {
            return environment -> environment.getGraphQlContext().get(GraphQLRequest.class);
        }
        if (HttpRequest.class.isAssignableFrom(type)) {
            return environment -> environment.getGraphQlContext().get(HttpRequest.class);
        }
        if (type.getName().equals(KotlinSupport.CONTINUATION)) {
            return environment -> null;
        }
        if (type == DataLoader.class) {
            return environment -> environment.getDataLoader(name);
        }
        return null;
    }

    /**
     * Binds a parameter of a resolver method.
     */
    @FunctionalInterface
    interface ParameterBinder {

        /**
         * @param environment the environment of the field
         * @return the value of the parameter
         */
        @Nullable Object bind(DataFetchingEnvironment environment);
    }
}
