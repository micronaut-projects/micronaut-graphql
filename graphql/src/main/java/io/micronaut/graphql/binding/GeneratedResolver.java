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

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

/**
 * A resolver method of a {@code @GraphQLApi} class and the field it resolves, as the annotation
 * processor bound it. Not for use in application code.
 *
 * @param beanType       the name of the {@code @GraphQLApi} class
 * @param method         the name of the method
 * @param parameterTypes the names of the erased types of the method's parameters, as
 *                       {@link Class#getTypeName()} gives them
 * @param operation      {@code query}, {@code mutation} or {@code subscription} for a field of a
 *                       root type, whose name the schema gives, or {@code null} for a field of
 *                       {@code typeName}
 * @param typeName       the type of the field, when {@code operation} is {@code null}
 * @param field          the name of the field
 * @param batched        whether the method is {@code @Batched}
 * @param sourceArgument whether the root field takes the {@code @Source} of a method that also
 *                       resolves a field of the source's type as an argument
 * @since 6.0.0
 */
@Internal
@SuppressWarnings("java:S6218") // the generated modules create resolvers, and nothing compares them
public record GeneratedResolver(String beanType,
                                String method,
                                String[] parameterTypes,
                                @Nullable String operation,
                                @Nullable String typeName,
                                String field,
                                boolean batched,
                                boolean sourceArgument) {
}
