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

import io.micronaut.context.BeanContext;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.GraphQLExecutionConfiguration;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

/**
 * Fails the startup of an application whose access rules cannot be checked, because no bean finds
 * the roles of a request's user: a resolver method with an access annotation other than one that
 * permits everyone, or introspection restricted to roles. It fails too for a resolver method that
 * an access annotation of a supertype of its bean does not apply to. The {@code GraphQL} bean is
 * built on first use, so its checks alone would let such an application start.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
final class AccessAnnotationCheck implements ApplicationEventListener<StartupEvent> {

    /**
     * The message of the failure for introspection roles without a roles resolver.
     */
    static final String NO_INTROSPECTION_ROLES_RESOLVER = "graphql.execution.introspection.roles is set, but no bean finds the"
            + " roles of a request's user. Add Micronaut Security, or a bean of type " + GraphQLRolesResolver.class.getName();

    private final BeanContext beanContext;
    private final GraphQLExecutionConfiguration configuration;
    private final @Nullable GraphQLRolesResolver rolesResolver;

    AccessAnnotationCheck(BeanContext beanContext, GraphQLExecutionConfiguration configuration, @Nullable GraphQLRolesResolver rolesResolver) {
        this.beanContext = beanContext;
        this.configuration = configuration;
        this.rolesResolver = rolesResolver;
    }

    @Override
    public void onApplicationEvent(StartupEvent event) {
        GraphQLExecutionConfiguration.IntrospectionConfiguration introspection = configuration.getIntrospection();
        if (rolesResolver == null && introspection.isEnabled() && !introspection.getRoles().isEmpty()) {
            throw new ConfigurationException(NO_INTROSPECTION_ROLES_RESOLVER);
        }
        for (BeanDefinition<?> definition : beanContext.getBeanDefinitions(Qualifiers.byStereotype(GraphQLApi.class))) {
            for (ExecutableMethod<?, ?> method : definition.getExecutableMethods()) {
                if (isResolver(method)) {
                    InheritedAccess.check(definition, method);
                    checkRoles(method);
                }
            }
        }
    }

    private void checkRoles(ExecutableMethod<?, ?> method) {
        if (rolesResolver == null && AccessRule.of(method.getAnnotationMetadata())
                .filter(rule -> !rule.permitAll() && !rule.denyAll()).isPresent()) {
            throw new ConfigurationException(noRolesResolver(method));
        }
    }

    /**
     * @param method a resolver method with an access annotation
     * @return the message of the failure for the method, without a roles resolver
     */
    static String noRolesResolver(ExecutableMethod<?, ?> method) {
        return "The resolver method " + method.getDescription(true) + " of " + method.getDeclaringType().getName()
                + " has an access annotation, but no bean finds the roles of a request's user. Add Micronaut Security, or a bean of type " + GraphQLRolesResolver.class.getName();
    }

    private static boolean isResolver(ExecutableMethod<?, ?> method) {
        return method.hasStereotype(Query.class) || method.hasStereotype(Mutation.class)
                || method.hasStereotype(Subscription.class) || method.hasStereotype(Field.class);
    }
}
