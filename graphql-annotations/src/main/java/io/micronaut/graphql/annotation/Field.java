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

import io.micronaut.context.annotation.Executable;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Binds a method to a field of an object type, resolved for each object of that type.
 *
 * <p>One parameter, annotated with {@link Source}, receives the object. Its type selects the
 * GraphQL type the field belongs to. With {@link Batched}, the parameter is a {@code List} of
 * objects and the method resolves the field for all of them at once.</p>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD})
@Executable
public @interface Field {

    /**
     * @return the field name, or empty to use the method name
     */
    String value() default "";

    /**
     * @return the GraphQL object type the field belongs to, or empty to use the GraphQL name of
     * the {@link Source} parameter's type. It cannot be an interface
     */
    String type() default "";
}
