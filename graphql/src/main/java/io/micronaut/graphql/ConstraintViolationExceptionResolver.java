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

import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import jakarta.validation.ElementKind;
import jakarta.validation.Path;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Reports the constraint violations of a resolver method's arguments as a
 * {@link GraphQLErrorType#BAD_REQUEST} error. Its message lists each violation, prefixed by the
 * path of the argument, and its {@code violations} extension holds them as entries with a
 * {@code path} and a {@code message}.
 *
 * @since 6.0.0
 */
@Singleton
@Requires(classes = ConstraintViolationException.class)
final class ConstraintViolationExceptionResolver implements GraphQLExceptionResolver {

    @Override
    public @Nullable GraphQLError resolve(Throwable exception, GraphQLError error) {
        if (!(exception instanceof ConstraintViolationException violationException)) {
            return null;
        }
        List<Map<String, Object>> violations = new ArrayList<>();
        StringJoiner message = new StringJoiner("; ", "Invalid arguments: ", "");
        for (ConstraintViolation<?> violation : violationException.getConstraintViolations()) {
            String path = argumentPath(violation.getPropertyPath());
            Map<String, Object> entry = new LinkedHashMap<>(2);
            entry.put("path", path);
            entry.put("message", violation.getMessage());
            violations.add(entry);
            message.add(path.isEmpty() ? violation.getMessage() : path + ": " + violation.getMessage());
        }
        return GraphqlErrorBuilder.newError()
                .message(message.toString())
                .errorType(GraphQLErrorType.BAD_REQUEST)
                .path(error.getPath())
                .locations(error.getLocations())
                .extensions(Map.of("violations", violations))
                .build();
    }

    /**
     * @param path the path of a violation, from the method
     * @return the path from the argument, such as {@code input.title}
     */
    private static String argumentPath(Path path) {
        StringJoiner joiner = new StringJoiner(".");
        for (Path.Node node : path) {
            if (node.getKind() == ElementKind.METHOD || node.getKind() == ElementKind.RETURN_VALUE || node.getName() == null) {
                continue;
            }
            joiner.add(node.getIndex() == null ? node.getName() : node.getName() + "[" + node.getIndex() + "]");
        }
        return joiner.toString();
    }
}
