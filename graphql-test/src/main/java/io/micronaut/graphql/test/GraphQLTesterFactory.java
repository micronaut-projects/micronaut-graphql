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
package io.micronaut.graphql.test;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;

/**
 * Makes a {@link GraphQLTester} that runs requests in process a bean, for tests to inject.
 *
 * @since 6.0.0
 */
@Factory
@Internal
final class GraphQLTesterFactory {

    @Singleton
    @Requires(beans = GraphQLExecutor.class)
    GraphQLTester graphQLTester(GraphQLExecutor executor, JsonMapper jsonMapper) {
        return GraphQLTester.create(executor, jsonMapper);
    }
}
