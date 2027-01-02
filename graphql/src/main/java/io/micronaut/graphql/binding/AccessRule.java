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

import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.expressions.EvaluatedExpressionReference;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Who may call a resolver method, from its access annotations, or those of its bean:
 * {@code io.micronaut.security.annotation.Secured}, or {@code jakarta.annotation.security}'s
 * {@code RolesAllowed}, {@code PermitAll} and {@code DenyAll}, directly or as stereotypes of an
 * annotation of the application. Read by name, so that neither Micronaut Security nor Jakarta
 * Annotations is needed on the classpath. As in Micronaut Security, {@code denyAll()} among the
 * values of {@code @Secured} denies everyone, whatever the other values are. The values of
 * {@code @RolesAllowed} are role names, with no special meaning.
 *
 * @param permitAll     anyone, authenticated or not
 * @param denyAll       no one
 * @param authenticated any authenticated user
 * @param roles         an authenticated user with one of these roles
 * @since 6.0.0
 */
@Internal
record AccessRule(boolean permitAll, boolean denyAll, boolean authenticated, Set<String> roles) {

    static final String SECURED = "io.micronaut.security.annotation.Secured";
    static final String ROLES_ALLOWED = "jakarta.annotation.security.RolesAllowed";
    static final String PERMIT_ALL = "jakarta.annotation.security.PermitAll";
    static final String DENY_ALL = "jakarta.annotation.security.DenyAll";

    static final List<String> ANNOTATIONS = List.of(SECURED, ROLES_ALLOWED, PERMIT_ALL, DENY_ALL);

    /**
     * Those with values, unlike the others.
     */
    static final Set<String> HAVE_VALUES = Set.of(SECURED, ROLES_ALLOWED);

    static final String IS_ANONYMOUS = "isAnonymous()";
    static final String IS_AUTHENTICATED = "isAuthenticated()";
    static final String DENY_ALL_RULE = "denyAll()";

    /**
     * The message of a resolver method, or a bean, with both {@code @RolesAllowed} and a
     * {@code @Secured} rule of its own.
     */
    static final String MIXED_ANNOTATIONS = "A resolver method, or its bean, has both @RolesAllowed and @Secured with rules"
            + " of its own. Use one of them";

    static final AccessRule DENY = new AccessRule(false, true, false, Set.of());

    /**
     * @param method the annotation metadata of a resolver method, which includes its bean's
     * @return the rule, if the method or its bean has an access annotation
     */
    static Optional<AccessRule> of(AnnotationMetadata method) {
        // the method's own annotations take precedence over its bean's; evaluate them separately
        // so a class-level @PermitAll cannot interfere with a method-level rule
        AccessRule declared = fromSource(method.getDeclaredMetadata());
        if (declared != null) {
            return Optional.of(declared);
        }
        return Optional.ofNullable(fromSource(method));
    }

    /**
     * @param property the annotation metadata of a property of a type
     * @param type     the annotation metadata of the type
     * @return the rule, if the property or its type has an access annotation; the property's own
     * annotations take precedence over those that it inherits, and both over its type's
     */
    static Optional<AccessRule> ofProperty(AnnotationMetadata property, AnnotationMetadata type) {
        return of(property).or(() -> ofType(type));
    }

    /**
     * @return the rule of a type: its own, unless that permits what one that it inherits restricts
     */
    private static Optional<AccessRule> ofType(AnnotationMetadata type) {
        AccessRule declared = fromSource(type.getDeclaredMetadata());
        return Optional.ofNullable(declared != null && !declared.permitAll() ? declared : fromSource(type));
    }

    /**
     * @param annotations the values of each access annotation of an element, by its name
     * @return the rule, or {@code null} if there is none, or two that cannot be combined
     */
    static @Nullable AccessRule of(Map<String, Set<String>> annotations) {
        if (annotations.containsKey(DENY_ALL)) {
            return DENY;
        }
        Set<String> roles = annotations.get(ROLES_ALLOWED);
        Set<String> rules = annotations.get(SECURED);
        if (roles != null && rules != null && !roles.equals(rules)) {
            return null;
        }
        if (roles != null) {
            return roles.isEmpty() ? DENY : new AccessRule(false, false, false, Set.copyOf(roles));
        }
        if (rules != null) {
            return secured(rules);
        }
        return annotations.containsKey(PERMIT_ALL) ? new AccessRule(true, false, false, Set.of()) : null;
    }

    /**
     * @param metadata the annotations of an element
     * @return whether one of them is an access annotation, directly or as a stereotype
     */
    static boolean isPresent(AnnotationMetadata metadata) {
        return ANNOTATIONS.stream().anyMatch(metadata::hasStereotype);
    }

    private static @Nullable AccessRule fromSource(AnnotationMetadata source) {
        // stereotypes, so that an annotation of the application that carries one counts
        if (source.hasStereotype(DENY_ALL)) {
            return DENY;
        }
        boolean rolesAllowed = source.hasStereotype(ROLES_ALLOWED);
        Set<String> rules = source.hasStereotype(SECURED) ? securedRules(source) : null;
        if (rolesAllowed) {
            return rolesAllowed(new LinkedHashSet<>(Arrays.asList(source.stringValues(ROLES_ALLOWED))), rules);
        }
        if (rules != null) {
            return secured(rules);
        }
        if (source.hasStereotype(PERMIT_ALL)) {
            return new AccessRule(true, false, false, Set.of());
        }
        return null;
    }

    /**
     * @param roles the roles of {@code @RolesAllowed}
     * @param rules the rules of {@code @Secured}, or {@code null} without the annotation
     */
    private static AccessRule rolesAllowed(Set<String> roles, @Nullable Set<String> rules) {
        // Micronaut Security maps @RolesAllowed to @Secured with the same values, which are
        // role names, not rules, so a role named denyAll() does not deny everyone. A @Secured
        // with any other values, even only some of the roles, is declared of its own
        if (rules != null && !rules.equals(roles)) {
            // the two cannot be combined without one of them being read differently than its
            // own framework reads it, so neither is chosen
            throw new ConfigurationException(MIXED_ANNOTATIONS + ": @RolesAllowed" + roles + ", @Secured" + rules);
        }
        return roles.isEmpty() ? DENY : new AccessRule(false, false, false, Set.copyOf(roles));
    }

    private static Set<String> securedRules(AnnotationMetadata source) {
        if (hasExpression(source)) {
            throw new ConfigurationException("The @Secured rule of a resolver method is an expression, which resolver methods do not support."
                    + " Use roles, isAuthenticated(), isAnonymous() or denyAll()");
        }
        return new LinkedHashSet<>(Arrays.asList(source.stringValues(SECURED)));
    }

    private static boolean hasExpression(AnnotationMetadata source) {
        AnnotationValue<?> annotation = source.getAnnotation(SECURED);
        if (annotation != null) {
            for (Object value : annotation.getValues().values()) {
                if (containsExpression(value)) {
                    return true;
                }
            }
        }
        for (String rule : source.stringValues(SECURED)) {
            if (rule.contains("#{")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsExpression(@Nullable Object value) {
        if (value instanceof EvaluatedExpressionReference) {
            return true;
        }
        if (value instanceof Object[] array) {
            for (Object element : array) {
                if (containsExpression(element)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * As Micronaut Security reads {@code @Secured}: {@code denyAll()} denies everyone, and
     * otherwise any one of the values grants access.
     */
    private static AccessRule secured(Set<String> values) {
        Set<String> rules = new LinkedHashSet<>(values);
        if (rules.contains(DENY_ALL_RULE)) {
            return DENY;
        }
        if (rules.contains(IS_ANONYMOUS)) {
            return new AccessRule(true, false, false, Set.of());
        }
        boolean authenticated = rules.remove(IS_AUTHENTICATED);
        return new AccessRule(false, !authenticated && rules.isEmpty(), authenticated, Set.copyOf(rules));
    }

    /**
     * @param userRoles the roles of the user, or {@code null} if the request is not authenticated
     * @return whether the user may call the method, and if not, why
     */
    Decision decide(@Nullable Collection<String> userRoles) {
        if (permitAll) {
            return Decision.ALLOWED;
        }
        if (userRoles == null) {
            return Decision.UNAUTHORIZED;
        }
        if (denyAll) {
            return Decision.FORBIDDEN;
        }
        if (authenticated || userRoles.stream().anyMatch(roles::contains)) {
            return Decision.ALLOWED;
        }
        return Decision.FORBIDDEN;
    }

    /**
     * Whether a user may call a resolver method.
     */
    enum Decision {
        ALLOWED,
        /**
         * The request is not authenticated, and the method needs it to be.
         */
        UNAUTHORIZED,
        /**
         * The user may not call the method.
         */
        FORBIDDEN
    }
}
