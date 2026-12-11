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

import graphql.GraphQLContext;
import graphql.GraphqlErrorBuilder;
import graphql.execution.DataFetcherResult;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import org.jspecify.annotations.Nullable;

/**
 * Checks the access rule of a resolver method before the method resolves the field. A user who
 * may not call it gets an error for the field, which is {@code null}, while the rest of the
 * response is resolved as usual.
 *
 * @since 6.0.0
 */
@Internal
final class SecuredDataFetcher implements DataFetcher<Object> {

    private final AccessRule rule;
    private final GraphQLRolesResolver rolesResolver;
    private final DataFetcher<?> delegate;

    SecuredDataFetcher(AccessRule rule, GraphQLRolesResolver rolesResolver, DataFetcher<?> delegate) {
        this.rule = rule;
        this.rolesResolver = rolesResolver;
        this.delegate = delegate;
    }

    @Override
    public @Nullable Object get(DataFetchingEnvironment environment) throws Exception {
        if (rule.permitAll()) {
            return delegate.get(environment);
        }
        GraphQLContext context = environment.getGraphQlContext();
        GraphQLRequest request = context.get(GraphQLRequest.class);
        AccessRule.Decision decision = rule.decide(request == null ? null : rolesResolver.roles(request, context));
        return switch (decision) {
            case ALLOWED -> delegate.get(environment);
            case UNAUTHORIZED -> denied(environment, GraphQLErrorType.UNAUTHORIZED, "Unauthorized");
            case FORBIDDEN -> denied(environment, GraphQLErrorType.FORBIDDEN, "Forbidden");
        };
    }

    private static DataFetcherResult<Object> denied(DataFetchingEnvironment environment, GraphQLErrorType type, String message) {
        return DataFetcherResult.newResult()
                .error(GraphqlErrorBuilder.newError(environment).errorType(type).message(message).build())
                .build();
    }
}
