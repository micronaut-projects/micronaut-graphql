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
 * Declares a custom directive in the schema that the annotation processor generates for a
 * code-first module, so that {@link GraphQLDirective} can apply it. Annotate a {@link GraphQLApi}
 * class of the module with the SDL of the definition:
 *
 * <pre>{@code
 * @GraphQLApi
 * @GraphQLDirectiveDefinition("directive @key(fields: String!) repeatable on OBJECT | INTERFACE")
 * public class ProductApi { ... }
 *
 * @Introspected
 * @GraphQLDirective("@key(fields: \"id\")")
 * public record Product(@GraphQLId String id, String name) { }
 * }</pre>
 *
 * <p>The generated schema lists the definitions first, in the order of the directives' names. A
 * module that compiles against a module that defines a directive applies it without defining it
 * again. A schema-first module declares its directives in its SDL files instead.</p>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(GraphQLDirectiveDefinitions.class)
@Target(ElementType.TYPE)
public @interface GraphQLDirectiveDefinition {

    /**
     * @return the SDL of one directive definition, such as {@code directive @audited on FIELD_DEFINITION}
     */
    String value();
}
