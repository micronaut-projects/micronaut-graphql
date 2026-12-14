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

import graphql.execution.DataFetcherResult;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import org.jspecify.annotations.Nullable;

/**
 * The access rule of a property that the default property fetcher reads, from the access
 * annotations of the property, or of its type, as for a resolver method and its bean.
 *
 * @since 6.0.0
 */
@Internal
public final class PropertyAccess {

    private final AccessRule rule;

    private PropertyAccess(AccessRule rule) {
        this.rule = rule;
    }

    /**
     * @param property the annotation metadata of the property
     * @param type     the annotation metadata of the type the property belongs to
     * @return the rule of the property, or {@code null} if it has none, or one that permits everyone
     */
    public static @Nullable PropertyAccess of(AnnotationMetadata property, AnnotationMetadata type) {
        AccessRule rule = AccessRule.ofProperty(property, type).orElse(null);
        return rule == null || rule.permitAll() ? null : new PropertyAccess(rule);
    }

    /**
     * @param rolesResolver finds the roles of the request's user, or {@code null} if no bean does,
     *                      which denies the property to every user
     * @param environment   the environment of the field
     * @return {@code null} if the user may read the property, or otherwise the result of the
     * field, with the error
     */
    public @Nullable DataFetcherResult<Object> check(@Nullable GraphQLRolesResolver rolesResolver, DataFetchingEnvironment environment) {
        return SecuredDataFetcher.check(rule, rolesResolver, environment);
    }
}
