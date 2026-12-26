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

import graphql.GraphQL;
import graphql.GraphQLContext;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.SchemaPrinter;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.util.StringUtils;
import io.micronaut.graphql.binding.GraphQLSchemaConfiguration;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;

import java.util.Collection;

/**
 * Serves the schema of the {@link GraphQL} bean as SDL at the GraphQL path followed by
 * {@code /schema}, and by {@code /schema.graphql}, where MicroProfile GraphQL serves it, when
 * {@value GraphQLSchemaConfiguration#PRINTER_ENABLED_CONFIG} is set.
 * Access obeys the configured {@link GraphQLExecutionConfiguration.IntrospectionConfiguration} policy.
 *
 * @since 6.0.0
 */
@Controller("${" + GraphQLConfiguration.PATH_CONFIG + ":" + GraphQLConfiguration.DEFAULT_PATH + "}")
@RequiresGraphQL
@Requires(property = GraphQLSchemaConfiguration.PRINTER_ENABLED_CONFIG, value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
public class GraphQLSchemaController {

    private final BeanProvider<GraphQL> graphQL;
    private final GraphQLExecutionConfiguration executionConfiguration;
    private final @Nullable GraphQLRolesResolver rolesResolver;
    @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
    private volatile @Nullable CachedSchema cachedSchema;

    /**
     * @param graphQL the GraphQL bean, resolved on each request so that a refreshed bean is printed
     * @deprecated Use {@link #GraphQLSchemaController(BeanProvider, GraphQLExecutionConfiguration, GraphQLRolesResolver)}
     */
    @Deprecated(since = "6.0.0", forRemoval = true)
    public GraphQLSchemaController(BeanProvider<GraphQL> graphQL) {
        this(graphQL, new GraphQLExecutionConfiguration(), null);
    }

    /**
     * @param graphQL                the GraphQL bean, resolved on each request so that a refreshed bean is printed
     * @param executionConfiguration the execution configuration providing the introspection policy
     * @param rolesResolver          the optional roles resolver used when introspection requires roles
     * @since 6.0.0
     */
    @Inject
    public GraphQLSchemaController(BeanProvider<GraphQL> graphQL,
                                   GraphQLExecutionConfiguration executionConfiguration,
                                   @Nullable GraphQLRolesResolver rolesResolver) {
        GraphQLExecutionConfiguration.IntrospectionConfiguration introspection = executionConfiguration.getIntrospection();
        if (introspection.isEnabled() && !introspection.getRoles().isEmpty() && rolesResolver == null) {
            // the schema would be printed for anyone, unlike what the configuration says
            throw new ConfigurationException("graphql.execution.introspection.roles is set, but no bean finds the roles of a"
                    + " request's user. Add Micronaut Security, or a bean of type " + GraphQLRolesResolver.class.getName());
        }
        this.graphQL = graphQL;
        this.executionConfiguration = executionConfiguration;
        this.rolesResolver = rolesResolver;
    }

    /**
     * @param httpRequest the HTTP request
     * @return the schema as SDL, or 401/403 if disallowed by introspection policy
     */
    @Get(uris = {"/schema", "/schema.graphql"}, produces = MediaType.TEXT_PLAIN + ";charset=utf-8")
    public HttpResponse<String> schema(HttpRequest<?> httpRequest) {
        GraphQLExecutionConfiguration.IntrospectionConfiguration introspection = executionConfiguration.getIntrospection();
        if (!introspection.isEnabled()) {
            return HttpResponse.status(HttpStatus.FORBIDDEN);
        }
        if (!introspection.getRoles().isEmpty()) {
            if (rolesResolver == null) {
                // no user can be shown to have one of the roles
                return HttpResponse.status(HttpStatus.FORBIDDEN);
            }
            GraphQLRequest request = GraphQLRequest.builder("{}")
                    .httpRequest(httpRequest)
                    .transport(GraphQLRequest.Transport.HTTP)
                    .build();
            Collection<String> roles = rolesResolver.roles(request, GraphQLContext.newContext().build());
            if (roles == null) {
                return HttpResponse.status(HttpStatus.UNAUTHORIZED);
            }
            if (roles.stream().noneMatch(introspection.getRoles()::contains)) {
                return HttpResponse.status(HttpStatus.FORBIDDEN);
            }
        }
        GraphQLSchema current = graphQL.get().getGraphQLSchema();
        CachedSchema cached = cachedSchema;
        if (cached != null && cached.schema() == current) {
            return HttpResponse.ok(cached.sdl());
        }
        String sdl = new SchemaPrinter().print(current);
        cachedSchema = new CachedSchema(current, sdl);
        return HttpResponse.ok(sdl);
    }

    private record CachedSchema(GraphQLSchema schema, String sdl) {
    }
}
