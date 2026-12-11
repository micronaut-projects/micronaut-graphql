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
package io.micronaut.graphql.processor;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * A resolver method and the schema field it resolves.
 *
 * @param kind      the kind of resolver
 * @param owner     the {@code @GraphQLApi} class
 * @param method    the method
 * @param typeName  the GraphQL type of the field: a root operation kind ({@code query},
 *                  {@code mutation} or {@code subscription}) for root fields, until the
 *                  schema names the root types, or the source type's GraphQL name
 * @param fieldName the GraphQL field name
 * @param source    the {@code @Source} parameter, for a {@link Kind#FIELD} binding
 * @param sourceType the GraphQL source type, past the list of a batched method
 * @param batched   whether the method is batched
 * @param arguments the parameters bound to field arguments, and their GraphQL names
 * @since 6.0.0
 */
record ResolverBinding(Kind kind,
                       ClassElement owner,
                       MethodElement method,
                       String typeName,
                       String fieldName,
                       @Nullable ParameterElement source,
                       @Nullable ClassElement sourceType,
                       boolean batched,
                       List<ArgumentBinding> arguments) {

    /**
     * @param rootTypes the root type of each operation kind
     * @return the GraphQL type the field belongs to, or {@code null} if the schema has no root
     * type for the operation kind
     */
    @Nullable String schemaTypeName(java.util.Map<String, String> rootTypes) {
        return kind == Kind.FIELD ? typeName : rootTypes.get(typeName);
    }

    /**
     * The kinds of resolver method.
     */
    enum Kind {
        QUERY("query"),
        MUTATION("mutation"),
        SUBSCRIPTION("subscription"),
        FIELD(null);

        private final @Nullable String operation;

        Kind(@Nullable String operation) {
            this.operation = operation;
        }

        @Nullable String operation() {
            return operation;
        }
    }

    /**
     * A parameter bound to a field argument.
     *
     * @param parameter the parameter
     * @param name      the argument name
     */
    record ArgumentBinding(ParameterElement parameter, String name) {
    }
}
