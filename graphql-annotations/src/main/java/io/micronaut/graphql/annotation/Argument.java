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
 * Binds a parameter to a field argument.
 *
 * <p>Parameters bind to the argument of the same name without this annotation, since the
 * compiler records parameter names. Use it to bind to an argument with another name, or to give
 * the argument of a generated schema a default value.</p>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.PARAMETER})
public @interface Argument {

    /**
     * @return the argument name, or empty to use the parameter name
     */
    String value() default "";

    /**
     * The default value of the argument in a schema that is generated from the resolver methods,
     * as a GraphQL value, such as {@code 10}, {@code "fiction"}, {@code FICTION} or
     * {@code [1, 2]}. A schema file gives the defaults of its own arguments.
     *
     * @return the default value, or empty for none
     * @since 6.0.0
     */
    String defaultValue() default "";
}
