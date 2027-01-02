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
 * The value of the data of a response that a {@link GraphQLClient} method returns, as the
 * response keys of the fields from the root, separated by dots: {@code book.author} returns the
 * author of the book. An empty path returns the data itself.
 *
 * <p>Without the annotation, a method returns the value of the root field when the operation
 * selects one, and else the data.</p>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RUNTIME)
@Target(ElementType.METHOD)
public @interface GraphQLPath {

    /**
     * @return the path, such as {@code book.author}, or an empty path for the data
     */
    String value();
}
