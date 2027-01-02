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
import graphql.execution.DataFetcherResult;
import graphql.execution.ValuesResolver;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.DataFetchingFieldSelectionSet;
import graphql.schema.GraphQLArgument;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLTypeUtil;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.FieldFetch;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.annotation.ContextValue;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.http.HttpRequest;
import org.dataloader.DataLoader;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import java.util.Locale;

/**
 * The data fetcher of a field that a resolver method resolves, one object at a time.
 *
 * @since 6.0.0
 */
final class ResolverDataFetcher implements DataFetcher<Object> {

    private static final Object[] EMPTY_ARGS = new Object[0];

    /**
     * The {@code @DefaultValue} of MicroProfile GraphQL, by name: an argument with it takes its
     * default value for an explicit null as well, as MicroProfile GraphQL binds it.
     */
    private static final String MICROPROFILE_DEFAULT_VALUE = "org.eclipse.microprofile.graphql.DefaultValue";

    private final ResolverMethod method;
    private final ParameterBinder[] binders;
    private final boolean subscription;
    private final boolean singleValued;
    private final @Nullable ConversionService formatter;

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
        this.singleValued = method.singleValued();
        // the value of a method with @Format is formatted into a string, as is each element of a list
        this.formatter = !subscription && FormattedValues.isFormatted(method.method().getAnnotationMetadata())
                ? converter.conversionService() : null;
        Argument<?>[] arguments = method.method().getArguments();
        this.binders = new ParameterBinder[arguments.length];
        for (int i = 0; i < arguments.length; i++) {
            binders[i] = binder(arguments[i], converter, sourceArgument, method.method().getDeclaringType());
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
        Object result = method.invoke(arguments, adapter, environment.getGraphQlContext().get(PropagatedContext.class),
                FieldFetch.current(environment));
        return formatter == null ? result : format(result);
    }

    private @Nullable Object format(@Nullable Object result) {
        AnnotationMetadata annotationMetadata = method.method().getAnnotationMetadata();
        if (result instanceof CompletionStage<?> stage) {
            CompletableFuture<?> formatted = stage.thenApply(this::format).toCompletableFuture();
            // cancelling the formatted value, when the operation is cancelled, cancels the method's
            formatted.whenComplete((value, error) -> {
                if (formatted.isCancelled()) {
                    stage.toCompletableFuture().cancel(true);
                }
            });
            return formatted;
        }
        if (result instanceof DataFetcherResult<?> fetcherResult) {
            return fetcherResult.map(data -> FormattedValues.format(data, annotationMetadata, formatter));
        }
        return FormattedValues.format(result, annotationMetadata, formatter);
    }

    private static ParameterBinder binder(Argument<?> argument, InputConverter converter, boolean sourceArgument, Class<?> owner) {
        AnnotationMetadata annotationMetadata = argument.getAnnotationMetadata();
        Class<?> type = argument.getType();
        if (annotationMetadata.hasAnnotation(Source.class) && !sourceArgument) {
            return DataFetchingEnvironment::getSource;
        }
        if (annotationMetadata.hasAnnotation(ContextValue.class)) {
            return contextValueBinder(argument, converter);
        }
        // an explicit @Argument, and the @Source of a root field, is an argument of the field, whatever its type.
        // The @Argument of a DataLoader names the loader instead
        boolean explicit = type != DataLoader.class
                && (annotationMetadata.hasAnnotation(io.micronaut.graphql.annotation.Argument.class)
                || annotationMetadata.hasAnnotation(Source.class));
        ParameterBinder binder = explicit ? null : typeBinder(argument);
        if (binder != null) {
            return binder;
        }
        String name = annotationMetadata.stringValue(io.micronaut.graphql.annotation.Argument.class)
                .filter(s -> !s.isEmpty())
                .orElseGet(() -> InputConverter.graphQLName(annotationMetadata, argument.getName()));
        // a nullable argument with a default value sent as an explicit null: a primitive and a Kotlin
        // type that is not nullable, which cannot be null, and an argument with the @DefaultValue of
        // MicroProfile GraphQL take the default value; any other argument is null, as GraphQL sends it
        boolean nullTakesDefault = type.isPrimitive() || annotationMetadata.hasAnnotation(MICROPROFILE_DEFAULT_VALUE)
                || InputConverter.nullTakesDefault(owner, argument);
        return environment -> {
            GraphQLArgument definition = environment.getFieldDefinition().getArgument(name);
            boolean present = environment.containsArgument(name);
            Object value = environment.getArgument(name);
            if (value == null && nullTakesDefault && definition != null && definition.hasSetDefaultValue()) {
                // before the conversion, which a null would fail for a primitive or a non-null parameter
                value = ValuesResolver.valueToInternalValue(definition.getArgumentDefaultValue(),
                        definition.getType(), environment.getGraphQlContext(), environment.getLocale());
                present = true;
            }
            return converter.convertArgument(name, present, value, argument,
                    definition == null ? null : definition.getType(), environment);
        };
    }

    private static ParameterBinder contextValueBinder(Argument<?> argument, InputConverter converter) {
        String key = argument.getAnnotationMetadata().stringValue(ContextValue.class).filter(s -> !s.isEmpty()).orElse(argument.getName());
        return environment -> {
            Object value = environment.getGraphQlContext().get(key);
            Object converted = converter.convert(value, argument);
            if (converted == null && argument.getType().isPrimitive()) {
                throw new IllegalStateException("Missing required @ContextValue('" + key + "') for primitive parameter " + argument.getName());
            }
            return converted;
        };
    }

    /**
     * @return the binder of a parameter that is bound by its type, or {@code null} if it is an argument
     */
    private static @Nullable ParameterBinder typeBinder(Argument<?> argument) {
        PrincipalBinding principal = PrincipalBinding.of(argument);
        if (principal != null) {
            return environment -> principal.bind(environment.getGraphQlContext());
        }
        return environmentBinder(argument.getAnnotationMetadata(), argument.getType(), argument.getName());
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
