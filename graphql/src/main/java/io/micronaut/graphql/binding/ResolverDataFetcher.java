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
import graphql.execution.ValuesResolver;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingFieldSelectionSet;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLTypeUtil;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.annotation.ContextValue;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.http.HttpRequest;
import org.dataloader.DataLoader;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * The data fetcher of a field that a resolver method resolves, one object at a time.
 *
 * @since 6.0.0
 */
final class ResolverDataFetcher implements DataFetcher<Object> {

    private static final Object[] EMPTY_ARGS = new Object[0];

    private final ResolverMethod method;
    private final ParameterBinder[] binders;
    private final boolean subscription;
    private final boolean singleValued;

    /**
     * @param method       the resolver method
     * @param converter    converts arguments
     * @param subscription whether the method resolves a subscription field
     */
    ResolverDataFetcher(ResolverMethod method, InputConverter converter, boolean subscription) {
        this.method = method;
        this.subscription = subscription;
        this.singleValued = method.singleValued();
        Argument<?>[] arguments = method.method().getArguments();
        this.binders = new ParameterBinder[arguments.length];
        for (int i = 0; i < arguments.length; i++) {
            binders[i] = binder(arguments[i], converter, InputConverter.nullTakesDefault(method.method().getDeclaringType(), arguments[i]));
        }
    }

    @Override
    public @Nullable Object get(DataFetchingEnvironment environment) {
        try {
            return resolve(environment);
        } catch (Error e) {
            // GraphQL Java takes only an exception for the failure of a field: an Error thrown here
            // would fail the operation, and lose the data of the other fields. That of a method that
            // runs on an executor fails its field too
            return CompletableFuture.failedFuture(e);
        }
    }

    private @Nullable Object resolve(DataFetchingEnvironment environment) {
        Object[] arguments;
        if (binders.length == 0) {
            arguments = EMPTY_ARGS;
        } else {
            arguments = new Object[binders.length];
            for (int i = 0; i < binders.length; i++) {
                arguments[i] = binders[i].bind(environment);
            }
        }
        ResolverMethod.ResultAdapter adapter = subscription
                ? ResolverMethod.ResultAdapter.subscription()
                : ResolverMethod.ResultAdapter.field(
                        GraphQLTypeUtil.unwrapNonNull(environment.getFieldType()) instanceof GraphQLList,
                        singleValued);
        return method.invoke(arguments, adapter, environment.getGraphQlContext().get(PropagatedContext.class));
    }

    /**
     * @param nullTakesDefault see {@link InputConverter#nullTakesDefault}
     */
    private static ParameterBinder binder(Argument<?> argument, InputConverter converter, boolean nullTakesDefault) {
        AnnotationMetadata annotationMetadata = argument.getAnnotationMetadata();
        Class<?> type = argument.getType();
        if (annotationMetadata.hasAnnotation(Source.class)) {
            return DataFetchingEnvironment::getSource;
        }
        if (annotationMetadata.hasAnnotation(ContextValue.class)) {
            String key = annotationMetadata.stringValue(ContextValue.class).filter(s -> !s.isEmpty()).orElse(argument.getName());
            return environment -> {
                Object value = environment.getGraphQlContext().get(key);
                Object converted = converter.convert(value, argument);
                if (converted == null && type.isPrimitive()) {
                    throw new IllegalStateException("Missing required @ContextValue('" + key + "') for primitive parameter " + argument.getName());
                }
                return converted;
            };
        }
        PrincipalBinding principal = PrincipalBinding.of(argument);
        if (principal != null) {
            return environment -> principal.bind(environment.getGraphQlContext());
        }
        ParameterBinder binder = environmentBinder(annotationMetadata, type, argument.getName());
        if (binder != null) {
            return binder;
        }
        String name = annotationMetadata.stringValue(io.micronaut.graphql.annotation.Argument.class)
                .filter(s -> !s.isEmpty())
                .orElseGet(() -> InputConverter.graphQLName(annotationMetadata, argument.getName()));
        return environment -> {
            GraphQLArgument definition = environment.getFieldDefinition().getArgument(name);
            Object value = environment.getArgument(name);
            if (value == null && nullTakesDefault && definition != null && definition.hasSetDefaultValue()) {
                value = ValuesResolver.valueToInternalValue(definition.getArgumentDefaultValue(), definition.getType(),
                        environment.getGraphQlContext(), environment.getLocale());
            }
            return converter.convertArgument(name, environment.containsArgument(name), value, argument,
                    definition == null ? null : definition.getType(), environment);
        };
    }

    private static @Nullable ParameterBinder environmentBinder(AnnotationMetadata annotationMetadata, Class<?> type, String name) {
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
            return environment -> PrincipalBinding.httpRequest(environment.getGraphQlContext());
        }
        if (type.getName().equals(KotlinSupport.CONTINUATION)) {
            return environment -> null;
        }
        if (type == DataLoader.class) {
            String loaderName = annotationMetadata.stringValue(io.micronaut.graphql.annotation.Argument.class)
                    .filter(s -> !s.isEmpty())
                    .or(() -> annotationMetadata.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()))
                    .orElse(name);
            return environment -> environment.getDataLoader(loaderName);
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
