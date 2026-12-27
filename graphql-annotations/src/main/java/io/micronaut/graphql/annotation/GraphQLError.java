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
package io.micronaut.graphql.annotation;

import io.micronaut.context.annotation.Executable;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a method of a bean that turns an exception that a data fetcher threw into the error, or
 * errors, that are reported to the client. The method's first parameter is the exception, of the
 * type that the method handles; it may also take the {@code graphql.schema.DataFetchingEnvironment}
 * of the field that failed, and the {@code graphql.GraphQLError} GraphQL Java made of the exception.
 * It returns a {@code graphql.GraphQLError}, a list of them, or {@code null} to leave the exception
 * to the next handler. The methods are found when the application starts, without reflection.
 *
 * <p>The method, or {@code io.micronaut.graphql.GraphQLExceptionHandler}, of the most specific type that the exception
 * is an instance of is asked first. The errors that it returns are reported with the path and the
 * locations of the field that failed, unless they have their own.</p>
 *
 * <pre>{@code
 * @Singleton
 * public class BookErrors {
 *
 *     @GraphQLError
 *     graphql.GraphQLError notFound(BookNotFoundException exception, DataFetchingEnvironment environment) {
 *         return graphql.GraphQLError.newError()
 *                 .message("No such book: " + environment.getArgument("id"))
 *                 .errorType(ErrorType.DataFetchingException)
 *                 .build();
 *     }
 * }
 * }</pre>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Executable(processOnStartup = true)
public @interface GraphQLError {
}
