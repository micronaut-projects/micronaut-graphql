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

import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import graphql.GraphqlErrorException;
import graphql.execution.ResultPath;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.StringUtils;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.GraphQLExceptionResolver;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.time.format.DateTimeParseException;

/**
 * Reports an argument value that does not parse as a date or a time, such as one that does not
 * match its {@code @DateFormat}, with the message that graphql-java gives an exception of a data
 * fetcher, {@code Exception while fetching data (<path>) : <parse error>}, as the MicroProfile
 * GraphQL TCK expects, rather than with Micronaut GraphQL's
 * {@code Invalid value for <argument>: <parse error>}. The error keeps its classification and
 * extensions.
 *
 * <p>It is enabled by {@value #ENABLED}, which is {@code false} by default.</p>
 *
 * @since 6.0.0
 */
@Singleton
@Internal
@Requires(classes = GraphQLExceptionResolver.class)
@Requires(property = DateParseErrorResolver.ENABLED, value = StringUtils.TRUE)
final class DateParseErrorResolver implements GraphQLExceptionResolver {

    /**
     * Whether a date or a time that does not parse is reported with the message of an exception
     * of a data fetcher, as the MicroProfile GraphQL TCK expects. Defaults to {@code false}.
     */
    static final String ENABLED = "graphql.microprofile.legacy-date-parse-errors";

    @Override
    public @Nullable GraphQLError resolve(Throwable exception, GraphQLError error) {
        if (!(exception instanceof GraphqlErrorException invalid) || invalid.getErrorType() != GraphQLErrorType.BAD_REQUEST) {
            return null;
        }
        DateTimeParseException parseError = parseError(invalid.getCause());
        if (parseError == null) {
            return null;
        }
        String path = error.getPath() == null ? "" : ResultPath.fromList(error.getPath()).toString();
        return GraphqlErrorBuilder.newError()
            .message("Exception while fetching data (" + path + ") : " + parseError.getMessage())
            .errorType(invalid.getErrorType())
            .extensions(invalid.getExtensions())
            .path(error.getPath())
            .locations(error.getLocations())
            .build();
    }

    private static @Nullable DateTimeParseException parseError(@Nullable Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof DateTimeParseException parseError) {
                return parseError;
            }
        }
        return null;
    }
}
