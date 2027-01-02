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
package io.micronaut.graphql.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Sets the GraphQL name of a type, field, argument or enum value. A class used as an input type
 * is named by {@link #input()}, or else by its name with {@code Input} appended, so that a class
 * can be both an object type and an input type.
 *
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
public @interface GraphQLName {

    /**
     * @return the GraphQL name, or empty for the default name
     */
    String value() default "";

    /**
     * @return on a class, the name of its input type, or empty for its name with {@code Input}
     * appended; on a property or a constructor parameter, its name as a field of the input type,
     * or empty for {@link #value()}
     */
    String input() default "";
}
