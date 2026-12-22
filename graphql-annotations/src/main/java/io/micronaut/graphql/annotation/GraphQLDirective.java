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
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Attaches a custom GraphQL schema directive application (for example, {@code "@key(fields: \"id\")"})
 * to a type, field, argument, input field, or enum value in generated code-first schemas. The
 * directive must be defined: by {@link GraphQLDirectiveDefinition} on a {@link GraphQLApi} class
 * of the module, or by a module it compiles against.
 *
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(GraphQLDirectives.class)
@Target({ElementType.TYPE, ElementType.METHOD, ElementType.FIELD, ElementType.RECORD_COMPONENT, ElementType.PARAMETER})
public @interface GraphQLDirective {

    /**
     * @return the directive text, with or without a leading {@code @}
     */
    String value();
}
