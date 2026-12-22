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
package io.micronaut.graphql.security;

import graphql.GraphQLContext;
import io.micronaut.graphql.GraphQLRequest;
import org.jspecify.annotations.Nullable;

import java.util.Collection;

/**
 * Finds the roles of the user that sends a GraphQL request, which access annotations on resolver
 * methods, such as {@code @Secured} and {@code @RolesAllowed}, and
 * {@code graphql.execution.introspection.roles} are checked against. With Micronaut Security on
 * the classpath, the roles of the {@code Authentication} that a graphql-ws connection interceptor
 * put into the context of the connection are used, or else those of the request's; another bean of
 * this type replaces that, for example to look the roles up afresh each time.
 *
 * <p>The roles are found on the thread that needs them, which may be an event loop thread, once
 * for the fields of a query or mutation, and for a subscription when it starts and before each of
 * its events: an implementation must not block. It is called in the propagated context of the
 * request, whatever that thread is.</p>
 *
 * @since 6.0.0
 */
@FunctionalInterface
public interface GraphQLRolesResolver {

    /**
     * @param request the GraphQL request
     * @param context the GraphQL context of the operation, which holds, for an operation of a
     *                graphql-ws connection, the payload of its {@code connection_init} message and
     *                what the connection interceptors put into the context of the connection
     * @return the roles of the authenticated user of the request, or {@code null} if the request is
     * not authenticated
     */
    @Nullable Collection<String> roles(GraphQLRequest request, GraphQLContext context);
}
