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
package io.micronaut.graphql.binding;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.inject.ExecutableMethod;

import java.util.Objects;

/**
 * Metadata describing an annotated resolver field passed to {@link GraphQLFieldDecorator}.
 *
 * @param typeName         the GraphQL type name owning the field (for example {@code Query} or {@code Book})
 * @param fieldName        the GraphQL field name
 * @param executableMethod the resolver executable method backing the field
 * @param subscription     whether the field is a subscription
 * @param batched          whether the field is a {@code @Batched} field resolver
 * @since 6.0.0
 */
public record GraphQLFieldDescriptor(
        String typeName,
        String fieldName,
        ExecutableMethod<?, ?> executableMethod,
        boolean subscription,
        boolean batched
) {

    /**
     * Validates non-null metadata components.
     */
    public GraphQLFieldDescriptor {
        Objects.requireNonNull(typeName, "typeName");
        Objects.requireNonNull(fieldName, "fieldName");
        Objects.requireNonNull(executableMethod, "executableMethod");
    }

    /**
     * @return the schema coordinate in {@code Type.field} form
     */
    public String coordinate() {
        return typeName + "." + fieldName;
    }

    /**
     * @return the annotation metadata of the resolver method
     */
    public AnnotationMetadata annotationMetadata() {
        return executableMethod.getAnnotationMetadata();
    }
}
