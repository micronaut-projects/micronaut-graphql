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
import io.micronaut.core.order.Ordered;
import org.jspecify.annotations.Nullable;

/**
 * Turns an exception thrown while fetching data into the error reported to the client. Resolvers
 * are beans, asked in {@link Ordered order}; the first that returns an error wins. When none does,
 * an exception that implements {@link GraphQLError} is reported as it is, one listed in
 * {@code graphql.execution.errors.show-messages-for} is reported with its message, and any other is
 * reported with a generic message, so that internal details do not leak.
 *
 * <pre>{@code
 * @Singleton
 * class NotFoundResolver implements GraphQLExceptionResolver {
 *     public GraphQLError resolve(Throwable exception, GraphQLError error) {
 *         if (exception instanceof BookNotFoundException) {
 *             return GraphQLError.newError()
 *                 .message("No such book")
 *                 .path(error.getPath())
 *                 .locations(error.getLocations())
 *                 .errorType(ErrorType.DataFetchingException)
 *                 .build();
 *         }
 *         return null;
 *     }
 * }
 * }</pre>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLExceptionResolver extends Ordered {

    /**
     * Resolves an exception.
     *
     * @param exception the exception thrown while fetching data
     * @param error     the error GraphQL Java made of it, which carries the path and locations
     * @return the error to report, or {@code null} to leave the exception to the next resolver
     */
    @Nullable GraphQLError resolve(Throwable exception, GraphQLError error);
}
