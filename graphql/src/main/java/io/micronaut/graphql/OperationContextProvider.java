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
package io.micronaut.graphql;

import graphql.GraphQLContext;
import io.micronaut.core.annotation.Internal;
import org.dataloader.BatchLoaderContextProvider;

/**
 * Gives a batch loader the GraphQL context of the operation its data loader belongs to, which can
 * be told from the data loader too, without calling a provider of the application.
 *
 * @param graphQLContext the GraphQL context of the operation
 * @since 6.0.0
 */
@Internal
public record OperationContextProvider(GraphQLContext graphQLContext) implements BatchLoaderContextProvider {

    @Override
    public Object getContext() {
        return graphQLContext;
    }
}
