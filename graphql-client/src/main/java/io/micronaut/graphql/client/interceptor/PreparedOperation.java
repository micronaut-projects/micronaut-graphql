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
package io.micronaut.graphql.client.interceptor;

import io.micronaut.core.annotation.Internal;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * What the GraphQL processor compiles a method of a GraphQL client into, so that the client does
 * not parse the document at runtime. The processor adds it to each method; it is not for
 * applications to use.
 *
 * @since 6.0.0
 */
@Internal
@Documented
@Retention(RUNTIME)
@Target(ElementType.METHOD)
public @interface PreparedOperation {

    /**
     * @return the document that is sent
     */
    String document();

    /**
     * @return the operation of the document to run, or empty when the document has one
     */
    String operationName() default "";

    /**
     * @return {@code query}, {@code mutation} or {@code subscription}
     */
    String type();

    /**
     * @return for each parameter of the method, the variable it binds
     */
    String[] variables() default {};

    /**
     * @return the variables with a default value in the document, which are left out of a request
     * whose parameter is null, so that the default applies
     */
    String[] defaulted() default {};

    /**
     * @return the response keys of the value of the data that the method returns
     */
    String[] path() default {};

    /**
     * @return whether the method returns a publisher of the elements of the list that the
     * operation selects. Without a schema the processor cannot tell whether the value is a list,
     * so a value that is not one is given as a single element.
     */
    boolean elements() default false;

    /**
     * @return SHA-256 hex digest of the document for Automatic Persisted Queries
     */
    String sha256() default "";

    /**
     * @return SHA-256 hex digest of the document as the application has it, or empty when that is the
     * one that is sent: the processor adds {@code __typename} to some. Development mode finds by it
     * that the file of the document changed since it was compiled.
     */
    String sourceSha256() default "";

    /**
     * @return whether to send the operation using HTTP {@code GET}
     */
    boolean useGet() default false;

    /**
     * @return whether the document uses {@code @defer} or {@code @stream} incremental delivery
     */
    boolean defer() default false;

    /**
     * @return whether {@code @stream} on the list whose elements the method returns is the only
     * incremental delivery the operation asks for, so that an element is complete as it arrives.
     * Otherwise a later payload may add to an element that arrived before.
     */
    boolean streamsElements() default false;

    /**
     * @return flattened {@code name\0value} static header entries declared on the client or method
     */
    String[] headers() default {};

    /**
     * @return for each method parameter, the header name bound via {@code @Header}, or empty
     */
    String[] headerParameters() default {};
}
