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

import io.micronaut.core.annotation.Internal;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The structured default value of an input field, as a constant GraphQL value, which Micronaut
 * GraphQL for MicroProfile gives the field, setter or constructor parameter of an input class
 * whose {@code @DefaultValue} of MicroProfile GraphQL is a JSON object or list, a null, or another
 * value that Micronaut's conversion service cannot convert from text to the type of the field. A
 * simple default, such as a number, an enum constant or a date, is given as
 * {@code @Bindable(defaultValue = ...)} instead: Micronaut Serialization converts the default of
 * {@code @Bindable} when it builds the deserializer of the class, and fails for the whole class if
 * no converter reads the text, as for a JSON object or list.
 *
 * <p>The generated schema gives the input field the default value and makes it nullable, the
 * schema validator checks it against the default of an SDL file, and an explicit null takes the
 * default, as it does for an argument with {@code @DefaultValue}. Micronaut GraphQL for
 * MicroProfile adds it; not for use in application code.</p>
 *
 * @since 6.0.0
 */
@Internal
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER})
public @interface GraphQLInputDefault {

    /**
     * @return the default value, as a constant GraphQL value
     */
    String value();
}
