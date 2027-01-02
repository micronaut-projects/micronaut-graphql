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

import graphql.schema.GraphQLScalarType;
import io.micronaut.core.order.Ordered;

import java.util.Collection;

/**
 * Provides custom {@link GraphQLScalarType} definitions that are automatically registered when
 * the GraphQL schema declares a scalar of the same name.
 *
 * <p>Multiple providers are ordered according to {@link Ordered}: when two providers supply a
 * scalar with the same name, the one with higher precedence (lower {@link #getOrder()}) wins.
 * Any scalar supplied by a provider overrides a built-in scalar of the same name, and an explicit
 * {@link RuntimeWiringConfigurer} still takes precedence over providers.</p>
 *
 * <p>Libraries that ship scalar providers should also include a
 * {@code META-INF/micronaut/graphql/scalars.properties} descriptor mapping Java type names to
 * GraphQL scalar names so code-first schema generation discovers them automatically.</p>
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLScalarProvider extends Ordered {

    /**
     * @return the scalar types supplied by this provider
     */
    Collection<GraphQLScalarType> getScalars();
}
