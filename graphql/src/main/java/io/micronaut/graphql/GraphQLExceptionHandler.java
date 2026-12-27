/*
 * Copyright 2017-2020 original authors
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
 * Turns an exception of a type that a data fetcher threw into the error that is reported to the
 * client. The handler of the most specific type that the exception is an instance of is asked
 * first, and the first error that a handler returns is reported; the type is the type argument of
 * the bean, which Micronaut resolves at compile time. Handlers of the same type are asked in
 * {@link Ordered} order. They are asked before the {@link GraphQLExceptionResolver} beans.
 *
 * <pre>{@code
 * @Singleton
 * public class BookNotFoundHandler implements GraphQLExceptionHandler<BookNotFoundException> {
 *
 *     @Override
 *     public GraphQLError handle(BookNotFoundException exception, GraphQLError error) {
 *         return GraphQLError.newError()
 *                 .message("No such book: " + exception.getId())
 *                 .errorType(ErrorType.DataFetchingException)
 *                 .build();
 *     }
 * }
 * }</pre>
 *
 * @param <T> the type of exception that the handler handles
 * @author Graeme Rocher
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLExceptionHandler<T extends Throwable> extends Ordered {

    /**
     * Handles an exception. The error that is returned is reported with the path and the locations
     * of the field that failed, unless it has its own.
     *
     * @param exception the exception thrown while fetching data
     * @param error     the error GraphQL Java made of it, which carries the path and locations
     * @return the error to report, or {@code null} to leave the exception to the next handler
     */
    @Nullable GraphQLError handle(T exception, GraphQLError error);
}
