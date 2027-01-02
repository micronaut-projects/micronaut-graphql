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
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.graphql.ContextFlux;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.OperationPropagatedContext;
import io.micronaut.graphql.StreamErrors;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.Collection;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Checks the access rule of a resolver method before the method resolves the field. A user who
 * may not call it gets an error for the field, which is {@code null}, while the rest of the
 * response is resolved as usual. The rule of a subscribed field is checked again for each event,
 * with the roles the roles resolver finds at that time: an event the user may no longer receive is
 * replaced by the error, and ends the subscription.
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
        DataFetcherResult<Object> denied = check(rule, rolesResolver, environment);
        if (denied != null) {
            return denied;
        }
        Object result = delegate.get(environment);
        return isSubscribedField(environment) ? checkingEachEvent(result, environment) : result;
    }

    /**
     * @return whether the field is the one a subscription subscribes to, whose fetcher gives the
     * stream of events, rather than a field of an event or of a query or mutation
     */
    private static boolean isSubscribedField(DataFetchingEnvironment environment) {
        OperationDefinition operation = environment.getOperationDefinition();
        return operation != null && operation.getOperation() == OperationDefinition.Operation.SUBSCRIPTION
                && environment.getExecutionStepInfo().getPath().getLevel() == 1;
    }

    /**
     * Checks the rule again for each event of the stream that the subscribed field gives, however
     * the stream is given.
     */
    private @Nullable Object checkingEachEvent(@Nullable Object result, DataFetchingEnvironment environment) {
        if (result instanceof Publisher<?> events) {
            return checkEachEvent(events, environment);
        }
        if (result instanceof CompletionStage<?> stage) {
            CompletableFuture<?> checked = stage.thenApply(value -> checkingEachEvent(value, environment))
                    .toCompletableFuture();
            // cancelling the stage, when the operation is cancelled, cancels the one the fetcher returned
            checked.whenComplete((value, error) -> {
                if (checked.isCancelled()) {
                    try {
                        stage.toCompletableFuture().cancel(true);
                    } catch (UnsupportedOperationException _) {
                        // stage does not support conversion to CompletableFuture
                    }
                }
            });
            return checked;
        }
        if (result instanceof DataFetcherResult<?> fetched && fetched.getData() instanceof Publisher<?> events) {
            return DataFetcherResult.newResult()
                    .data(checkEachEvent(events, environment))
                    .errors(fetched.getErrors())
                    .localContext(fetched.getLocalContext())
                    .extensions(fetched.getExtensions())
                    .build();
        }
        return result;
    }

    /**
     * Before each event, finds the roles of the user again and checks the rule. When the user may
     * no longer receive the events, the event is replaced by the error, and the subscription ends.
     */
    private Publisher<Object> checkEachEvent(Publisher<?> events, DataFetchingEnvironment environment) {
        return ContextFlux.<Object>inCurrent(events).handle((event, sink) -> {
            AccessRule.Decision decision = StreamErrors.signalled(() -> rule.decide(lookupRoles(environment)));
            if (decision == AccessRule.Decision.ALLOWED) {
                sink.next(event);
            } else {
                sink.next(denied(environment, decision));
                // cancels the source of the events
                sink.complete();
            }
        });
    }

    /**
     * Checks an access rule for the field being fetched, with the roles found once for the
     * operation, or for the event of a subscription.
     *
     * @param rule          the rule
     * @param rolesResolver finds the roles of the request's user, or {@code null} if no bean does,
     *                      which denies every user a rule that does not permit everyone
     * @param environment   the environment of the field
     * @return {@code null} if the user may fetch the field, or otherwise the result of the field,
     * with the error
     */
    static @Nullable DataFetcherResult<Object> check(AccessRule rule, @Nullable GraphQLRolesResolver rolesResolver,
                                                     DataFetchingEnvironment environment) {
        if (rule.permitAll()) {
            return null;
        }
        AccessRule.Decision decision = rule.decide(resolveRoles(rolesResolver, environment));
        return decision == AccessRule.Decision.ALLOWED ? null : denied(environment, decision);
    }

    private static @Nullable Collection<String> resolveRoles(@Nullable GraphQLRolesResolver resolver, DataFetchingEnvironment environment) {
        if (resolver == null) {
            // @DenyAll without a roles resolver denies every request without an external lookup
            return null;
        }
        GraphQLContext context = environment.getGraphQlContext();
        RolesCache cache = context.computeIfAbsent(ROLES_KEY, key -> new RolesCache());
        return cache.roles(scope(environment), () -> lookupRoles(resolver, environment));
    }

    private @Nullable Collection<String> lookupRoles(DataFetchingEnvironment environment) {
        return lookupRoles(rolesResolver, environment);
    }

    /**
     * Finds the roles in the context of the operation, as its resolver methods run: the field can be
     * fetched on the thread that gave the value of its parent, or the event of the subscription.
     */
    private static @Nullable Collection<String> lookupRoles(@Nullable GraphQLRolesResolver resolver, DataFetchingEnvironment environment) {
        if (resolver == null) {
            return null;
        }
        GraphQLContext context = environment.getGraphQlContext();
        GraphQLRequest request = context.get(GraphQLRequest.class);
        if (request == null) {
            return null;
        }
        PropagatedContext operation = OperationPropagatedContext.withCurrent(context.get(PropagatedContext.class));
        return operation == null
                ? resolver.roles(request, context)
                : operation.propagate(() -> resolver.roles(request, context));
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

    private static DataFetcherResult<Object> denied(DataFetchingEnvironment environment, AccessRule.Decision decision) {
        boolean authenticated = decision == AccessRule.Decision.FORBIDDEN;
        return DataFetcherResult.newResult()
                .error(GraphqlErrorBuilder.newError(environment)
                        .errorType(authenticated ? GraphQLErrorType.FORBIDDEN : GraphQLErrorType.UNAUTHORIZED)
                        .message(authenticated ? "Forbidden" : "Unauthorized")
                        .build())
                .build();
    }

    /**
     * The roles of an operation's user, found once for the fields of a query or mutation, and
     * again for each event of a subscription, so that a long-lived subscription does not keep the
     * roles its user had when it started. Fields fetched at the same time wait for one lookup.
     */
    private static final class RolesCache {

        private @Nullable Object operationRoles;
        private final WeakHashMap<Object, Object> scopedRoles = new WeakHashMap<>();

        synchronized @Nullable Collection<String> roles(@Nullable Object currentScope, Supplier<@Nullable Collection<String>> lookup) {
            Object cached = currentScope == null ? operationRoles : scopedRoles.get(currentScope);
            if (cached == null) {
                Collection<String> found = lookup.get();
                cached = found == null ? UNAUTHENTICATED : found;
                if (currentScope == null) {
                    operationRoles = cached;
                } else {
                    scopedRoles.put(currentScope, cached);
                }
            }
            return cached == UNAUTHENTICATED ? null : castRoles(cached);
        }

        @SuppressWarnings("unchecked")
        private static Collection<String> castRoles(Object roles) {
            return (Collection<String>) roles;
        }
    }
}
