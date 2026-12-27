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
package example.scalars;

import graphql.scalars.ExtendedScalars;
import graphql.schema.GraphQLScalarType;
import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.binding.GraphQLScalarProvider;
import jakarta.inject.Singleton;

import java.util.Collection;
import java.util.List;

/**
 * A provider of the application for a name that the module has too.
 */
@Singleton
@Requires(property = "spec.user-url", value = "true")
class UserUrlScalar implements GraphQLScalarProvider {

    static final String DESCRIPTION = "the application's Url";

    @Override
    public Collection<GraphQLScalarType> getScalars() {
        return List.of(GraphQLScalarType.newScalar(ExtendedScalars.Url).description(DESCRIPTION).build());
    }

    // the lowest precedence that still wins over the module, which a default order would not test
    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE - 1;
    }
}
