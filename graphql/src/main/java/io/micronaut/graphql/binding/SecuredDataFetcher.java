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
import graphql.execution.ExecutionStepInfo;
import graphql.language.OperationDefinition;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.function.Supplier;

/**
 * Checks the access rule of a resolver method before the method resolves the field. A user who
 * may not call it gets an error for the field, which is {@code null}, while the rest of the
 * response is resolved as usual.
 *
 * @since 6.0.0
 */
@Internal
final class SecuredDataFetcher implements DataFetcher<Object> {

    private static final Object ROLES_KEY = new Object();
    private static final Object UNAUTHENTICATED = new Object();

    private final AccessRule rule;
    private final @Nullable GraphQLRolesResolver rolesResolver;
    private final DataFetcher<?> delegate;

    SecuredDataFetcher(AccessRule rule, @Nullable GraphQLRolesResolver rolesResolver, DataFetcher<?> delegate) {
        this.rule = rule;
        this.rolesResolver = rolesResolver;
        this.delegate = delegate;
    }

    @Override
    public @Nullable Object get(DataFetchingEnvironment environment) throws Exception {
        if (rule.permitAll()) {
            return delegate.get(environment);
        }
        AccessRule.Decision decision = rule.decide(resolveRoles(environment));
        return switch (decision) {
            case ALLOWED -> delegate.get(environment);
            case UNAUTHORIZED -> denied(environment, GraphQLErrorType.UNAUTHORIZED, "Unauthorized");
            case FORBIDDEN -> denied(environment, GraphQLErrorType.FORBIDDEN, "Forbidden");
        };
    }

    private @Nullable Collection<String> resolveRoles(DataFetchingEnvironment environment) {
        GraphQLRolesResolver resolver = rolesResolver;
        if (resolver == null) {
            // @DenyAll without a roles resolver denies every request without an external lookup
            return null;
        }
        GraphQLContext context = environment.getGraphQlContext();
        RolesCache cache = context.computeIfAbsent(ROLES_KEY, key -> new RolesCache());
        return cache.roles(scope(environment), () -> {
            GraphQLRequest request = context.get(GraphQLRequest.class);
            return request == null ? null : resolver.roles(request, context);
        });
    }

    /**
     * What a lookup of the roles is good for: the whole operation, or for a subscription, the
     * event being resolved. GraphQL Java gives each event a new step info for the subscribed
     * field, from which the fields of the event descend, whatever the event's payload.
     */
    private static @Nullable Object scope(DataFetchingEnvironment environment) {
        OperationDefinition operation = environment.getOperationDefinition();
        if (operation == null || operation.getOperation() != OperationDefinition.Operation.SUBSCRIPTION) {
            return null;
        }
        ExecutionStepInfo info = environment.getExecutionStepInfo();
        while (info != null && info.getPath().getLevel() > 1) {
            info = info.getParent();
        }
        return info;
    }

    private static DataFetcherResult<Object> denied(DataFetchingEnvironment environment, GraphQLErrorType type, String message) {
        return DataFetcherResult.newResult()
                .error(GraphqlErrorBuilder.newError(environment).errorType(type).message(message).build())
                .build();
    }

    /**
     * The roles of an operation's user, found once for the fields of a query or mutation, and
     * again for each event of a subscription, so that a long-lived subscription does not keep the
     * roles its user had when it started. Fields fetched at the same time wait for one lookup.
     */
    private static final class RolesCache {

        private @Nullable Object scope;
        private @Nullable Object roles;

        synchronized @Nullable Collection<String> roles(@Nullable Object currentScope, Supplier<@Nullable Collection<String>> lookup) {
            if (roles == null || scope != currentScope) {
                Collection<String> found = lookup.get();
                scope = currentScope;
                roles = found == null ? UNAUTHENTICATED : found;
            }
            return roles == UNAUTHENTICATED ? null : castRoles(roles);
        }

        @SuppressWarnings("unchecked")
        private static Collection<String> castRoles(Object roles) {
            return (Collection<String>) roles;
        }
    }
}
