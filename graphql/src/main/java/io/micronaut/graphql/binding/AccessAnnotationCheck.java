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
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.type.Argument;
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

import java.util.Collection;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletionStage;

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
        Set<Class<?>> checkedTypes = rolesResolver == null ? new HashSet<>() : Set.of();
        for (BeanDefinition<?> definition : beanContext.getBeanDefinitions(Qualifiers.byStereotype(GraphQLApi.class))) {
            for (ExecutableMethod<?, ?> method : definition.getExecutableMethods()) {
                if (isResolver(method)) {
                    InheritedAccess.check(definition, method);
                    checkRoles(method);
                    if (rolesResolver == null) {
                        checkOutputType(method.getReturnType().asArgument(), checkedTypes);
                    }
                }
            }
        }
    }

    private void checkOutputType(Argument<?> argument, Set<Class<?>> checkedTypes) {
        Class<?> type = argument.getType();
        if (type.isPrimitive() || type.getName().startsWith("java.") && !Collection.class.isAssignableFrom(type)
                && type != Optional.class && !CompletionStage.class.isAssignableFrom(type)) {
            return;
        }
        if (type.isArray()) {
            Argument<?> component = argument.componentType();
            if (component != null) {
                checkOutputType(component, checkedTypes);
            }
            return;
        }
        Argument<?>[] typeParams = argument.getTypeParameters();
        if (typeParams.length > 0 && (Collection.class.isAssignableFrom(type) || type == Optional.class
                || CompletionStage.class.isAssignableFrom(type) || argument.isAsyncOrReactive())) {
            for (Argument<?> param : typeParams) {
                checkOutputType(param, checkedTypes);
            }
            return;
        }
        if (!checkedTypes.add(type)) {
            return;
        }
        BeanIntrospection<?> introspection = BeanIntrospector.SHARED.findIntrospection(type).orElse(null);
        if (introspection == null) {
            return;
        }
        for (BeanProperty<?, ?> property : introspection.getBeanProperties()) {
            if (!property.isWriteOnly()) {
                if (AccessRule.ofProperty(property.getAnnotationMetadata(), introspection.getAnnotationMetadata())
                        .filter(rule -> !rule.permitAll() && !rule.denyAll()).isPresent()) {
                    throw new ConfigurationException("The property " + property.getName() + " of " + type.getName()
                            + " has an access annotation, but no bean finds the roles of a request's user. Add Micronaut Security, or a bean of type "
                            + GraphQLRolesResolver.class.getName());
                }
                checkOutputType(property.asArgument(), checkedTypes);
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
