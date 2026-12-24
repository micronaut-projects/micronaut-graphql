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
import graphql.schema.GraphQLSchema;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.Map;

/**
 * The schema that a request executes against, as an interceptor learns it: that of the
 * {@link graphql.GraphQL} that executes the request, or the one an
 * {@link graphql.execution.instrumentation.Instrumentation#instrumentSchema instrumentation}
 * selected for it, which may have fields that the schema of the {@link graphql.GraphQL} bean does
 * not. The instrumentations of the {@link graphql.GraphQL} bean record it.
 *
 * @since 6.0.0
 */
@Internal
public final class ExecutionSchema {

    private static final String KEY = ExecutionSchema.class.getName();

    @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
    private volatile @Nullable GraphQLSchema schema;

    private ExecutionSchema() {
    }

    /**
     * @param request a request that is not yet executed
     * @return what records the schema that the request executes against
     */
    public static ExecutionSchema of(GraphQLRequest request) {
        ExecutionSchema executionSchema = new ExecutionSchema();
        request.configureExecutionInput(builder -> builder.graphQLContext(Map.of(KEY, executionSchema)));
        return executionSchema;
    }

    /**
     * @return the schema that the request executed against, or {@code null} if it was not
     * executed, or by a {@link graphql.GraphQL} without the instrumentations that record it
     */
    public @Nullable GraphQLSchema get() {
        return schema;
    }

    /**
     * Records the schema that a request executes against, for an interceptor that asked for it.
     *
     * @param context the context of the request
     * @param schema  the schema
     */
    static void record(GraphQLContext context, GraphQLSchema schema) {
        ExecutionSchema executionSchema = context.get(KEY);
        if (executionSchema != null) {
            executionSchema.schema = schema;
        }
    }
}
