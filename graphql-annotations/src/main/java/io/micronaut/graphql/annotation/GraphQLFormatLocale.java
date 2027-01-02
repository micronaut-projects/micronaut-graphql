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
 * Sets the locale of the format that Micronaut's {@code @Format} gives a field, an argument or an
 * input field: the runtime formats a date, a time or a number into a string, and parses it, in this
 * locale rather than the default locale. It goes on the same element as {@code @Format}, as in
 * {@code @GraphQLScalar("String") @Format("#,##0.00") @GraphQLFormatLocale("de-DE") BigDecimal price}.
 *
 * <p>The module of MicroProfile GraphQL sets it for the locale of {@code @DateFormat} and
 * {@code @NumberFormat}.</p>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
public @interface GraphQLFormatLocale {

    /**
     * @return the locale, as a BCP 47 language tag, such as {@code en-GB}
     */
    String value();
}
