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
package io.micronaut.graphql.client.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * The GraphQL operation that a method of a {@link GraphQLClient} runs: a query, a mutation or a
 * subscription, as its document declares.
 *
 * <p>The document is given inline, with {@link #value()}, or read from a file of the directory of
 * the GraphQL client files, {@code src/main/resources/graphql-client} by default, with
 * {@link #documentName()}: {@code documentName = "bookById"} reads {@code bookById.graphql}, or
 * {@code bookById.gql}. The file is read when the application compiles, and its text compiled into
 * the client.</p>
 *
 * <p>The parameters of the method are the variables of the operation, by name or by
 * {@link GraphQLVariable}. The method returns the value of the field the operation selects at its
 * root, or at the {@link GraphQLPath}, as its return type: an object, a list or a scalar, a
 * {@link io.micronaut.graphql.client.GraphQLResponse} with the errors and extensions of the
 * response, or one of them in a {@code CompletionStage} or a {@code Publisher}. A subscription
 * returns a {@code Publisher} of the values of its events.</p>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RUNTIME)
@Target(ElementType.METHOD)
public @interface GraphQLOperation {

    /**
     * @return the GraphQL document, if it is not read from a file
     */
    String value() default "";

    /**
     * @return the name of a document file of the GraphQL client directory, without its
     * {@code .graphql} or {@code .gql} extension, if the document is not given inline. It may be a
     * path that leaves the directory, as {@link GraphQLClient#schema()} may
     */
    String documentName() default "";

    /**
     * @return the operation of the document to run, which a document with several operations
     * needs
     */
    String operationName() default "";

    /**
     * @return whether to send query operations over HTTP {@code GET} instead of {@code POST}
     */
    boolean useGet() default false;
}
