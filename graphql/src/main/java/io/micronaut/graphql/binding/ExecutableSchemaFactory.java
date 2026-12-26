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

import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.TypeDefinitionRegistry;

/**
 * Builds the executable {@link GraphQLSchema} from the merged SDL {@link TypeDefinitionRegistry}
 * and wired {@link RuntimeWiring} of {@code @GraphQLApi} beans.
 *
 * <p>Declare a {@code @Singleton} bean of this type to customize schema construction, such as
 * transforming the schema with Apollo Federation while keeping annotated resolvers and data loaders.</p>
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface ExecutableSchemaFactory {

    /**
     * Builds the executable GraphQL schema.
     *
     * @param registry the merged type definition registry
     * @param wiring   the runtime wiring containing annotated resolvers and configurers
     * @return the executable schema
     */
    GraphQLSchema build(TypeDefinitionRegistry registry, RuntimeWiring wiring);
}
