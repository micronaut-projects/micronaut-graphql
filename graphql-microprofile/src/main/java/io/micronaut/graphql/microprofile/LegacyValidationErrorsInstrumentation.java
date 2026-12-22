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

import graphql.ExecutionResult;
import graphql.ExecutionResultImpl;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.validation.ValidationError;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.StringUtils;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reports a request that fails validation as the MicroProfile GraphQL TCK expects, with the
 * messages of an older graphql-java and a {@code data} entry, which the GraphQL over HTTP
 * specification leaves out of the response to a request that does not validate:
 *
 * <ul>
 *     <li>a message reads {@code Validation error of type <type>: <description> @ '<path>'},
 *     rather than {@code Validation error (<type>@[<path>]) : <description>};</li>
 *     <li>a literal that is not a valid value of a scalar is reported without the scalar's
 *     explanation, as {@code ... is not a valid 'Int' @ 'updateItemPowerLevel'}, and its root
 *     field is null in {@code data};</li>
 *     <li>an enum literal that is not a value of the enum is explained as the older graphql-java
 *     did;</li>
 *     <li>for any other validation error, {@code data} is null.</li>
 * </ul>
 *
 * <p>The result keeps no data for the rest of the application, so that the HTTP status and the
 * outcome of the request do not change: only the response body has the {@code data} entry.</p>
 *
 * <p>It is enabled by {@value #ENABLED}, which is {@code false} by default.</p>
 *
 * @since 6.0.0
 */
@Singleton
@Internal
@Requires(classes = Instrumentation.class)
@Requires(property = LegacyValidationErrorsInstrumentation.ENABLED, value = StringUtils.TRUE)
final class LegacyValidationErrorsInstrumentation implements Instrumentation {

    /**
     * Whether a request that fails validation is reported as the MicroProfile GraphQL TCK expects.
     * Defaults to {@code false}.
     */
    static final String ENABLED = "graphql.microprofile.legacy-validation-errors";

    /**
     * The prefix of graphql-java that a description starts with: the type of the error and the path, if it has one.
     */
    private static final Pattern PREFIX = Pattern.compile("Validation error \\([^@)]*(?:@\\[[^]]*])?\\) : (.*)", Pattern.DOTALL);

    /**
     * A literal that is not a valid value of a type, followed by the explanation of graphql-java.
     */
    private static final Pattern NOT_VALID = Pattern.compile("(.* is not a valid '([^']+)')( - .*)?", Pattern.DOTALL);

    /**
     * The explanation of an enum literal that is not a value of the enum.
     */
    private static final Pattern NOT_AN_ENUM_VALUE = Pattern.compile(" - Literal value not in allowable values for enum '[^']*' - (.*)",
        Pattern.DOTALL);

    @Override
    public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult executionResult,
                                                                        InstrumentationExecutionParameters parameters,
                                                                        @Nullable InstrumentationState state) {
        if (executionResult.isDataPresent() || executionResult.getErrors().isEmpty()
            || !executionResult.getErrors().stream().allMatch(ValidationError.class::isInstance)) {
            return CompletableFuture.completedFuture(executionResult);
        }
        GraphQLSchema schema = parameters.getSchema();
        List<GraphQLError> errors = new ArrayList<>(executionResult.getErrors().size());
        // the root fields that are null in the data entry
        Map<String, @Nullable Object> data = new LinkedHashMap<>();
        for (GraphQLError error : executionResult.getErrors()) {
            errors.add(legacyError((ValidationError) error, schema, data));
        }
        return CompletableFuture.completedFuture(new LegacyValidationResult(errors, data.isEmpty() ? null : data));
    }

    /**
     * @param data the data entry, to which the root field of a literal that is not a valid value of a
     *             scalar is added
     */
    private static GraphQLError legacyError(ValidationError error, @Nullable GraphQLSchema schema, Map<String, @Nullable Object> data) {
        String description = description(error);
        Matcher notValid = description == null ? null : NOT_VALID.matcher(description);
        if (notValid != null && notValid.matches()) {
            if (schema != null && schema.getType(notValid.group(2)) instanceof GraphQLScalarType) {
                description = notValid.group(1);
                List<String> path = error.getQueryPath();
                if (path != null && !path.isEmpty()) {
                    data.put(path.get(0), null);
                }
            } else {
                description = notValid.group(1) + enumExplanation(notValid.group(3));
            }
        }
        return GraphqlErrorBuilder.newError()
            .message(message(error, description))
            .locations(error.getLocations())
            .errorType(error.getErrorType())
            .extensions(error.getExtensions())
            .build();
    }

    /**
     * @return the explanation of a literal, as the older graphql-java gave it if the literal is not a
     * value of an enum
     */
    private static String enumExplanation(@Nullable String explanation) {
        if (explanation == null) {
            return "";
        }
        Matcher enumValue = NOT_AN_ENUM_VALUE.matcher(explanation);
        return enumValue.matches() ? " - Expected enum literal value not in allowable values -  " + enumValue.group(1) + "." : explanation;
    }

    private static @Nullable String description(ValidationError error) {
        String description = error.getDescription();
        if (description != null) {
            Matcher prefix = PREFIX.matcher(description);
            if (prefix.matches()) {
                return prefix.group(1);
            }
        }
        return description;
    }

    private static String message(ValidationError error, @Nullable String description) {
        StringBuilder message = new StringBuilder("Validation error of type ")
            .append(error.getValidationErrorType())
            .append(": ")
            .append(description);
        List<String> path = error.getQueryPath();
        if (path != null && !path.isEmpty()) {
            message.append(" @ '").append(String.join("/", path)).append('\'');
        }
        return message.toString();
    }

    /**
     * A result without data, whose response body has a {@code data} entry all the same.
     */
    private static final class LegacyValidationResult extends ExecutionResultImpl {

        private final @Nullable Map<String, Object> data;

        LegacyValidationResult(List<GraphQLError> errors, @Nullable Map<String, Object> data) {
            super(errors);
            this.data = data;
        }

        private LegacyValidationResult(ExecutionResultImpl result, @Nullable Map<String, Object> data) {
            super(result);
            this.data = data;
        }

        @Override
        public ExecutionResult transform(Consumer<ExecutionResult.Builder<?>> builderConsumer) {
            // mapping the errors, for example to add their codes, keeps the data entry
            ExecutionResult transformed = super.transform(builderConsumer);
            return transformed instanceof ExecutionResultImpl result && !result.isDataPresent()
                ? new LegacyValidationResult(result, data) : transformed;
        }

        @Override
        public Map<String, Object> toSpecification() {
            Map<String, Object> specification = new LinkedHashMap<>();
            specification.put("data", data);
            specification.putAll(super.toSpecification());
            return specification;
        }
    }
}
