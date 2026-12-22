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
package io.micronaut.graphql.processor;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.graphql.annotation.GraphQLName;
import jakarta.annotation.security.RolesAllowed;

import java.util.List;

/**
 * Precompiled generic records, as a library ships them, with an access annotation on a component.
 */
public final class SecuredPages {

    private SecuredPages() {
    }

    /**
     * Introspected with the annotation metadata of its components.
     *
     * @param items the items of the page
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    @Introspected
    public record Checked<T>(List<T> items, @RolesAllowed("ADMIN") int total) {
    }

    /**
     * Introspected without annotation metadata.
     *
     * @param items the items of the page
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    @Introspected(annotationMetadata = false)
    public record WithoutMetadata<T>(List<T> items, @RolesAllowed("ADMIN") int total) {
    }

    /**
     * Introspected without the annotated component.
     *
     * @param items the items of the page
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    @Introspected(excludes = "total")
    public record Excluding<T>(List<T> items, @RolesAllowed("ADMIN") int total) {
    }

    /**
     * Annotated itself, and introspected without one of its components.
     *
     * @param items the items of the page
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    @Introspected(excludes = "total")
    @RolesAllowed("ADMIN")
    public record RecordExcluding<T>(List<T> items, int total) {
    }

    /**
     * Not introspected.
     *
     * @param items the items of the page
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    public record Plain<T>(List<T> items, @RolesAllowed("ADMIN") int total) {
    }

    /**
     * Introspected, with a component named for the field of the annotated one.
     *
     * @param items the items of the page
     * @param total how many items there are in all
     * @param count how many items there are in all, named for the same field
     * @param <T>   the type of the items
     */
    @Introspected
    public record Shadowed<T>(List<T> items, @RolesAllowed("ADMIN") int total, @GraphQLName("total") int count) {
    }

    /**
     * Introspected, with three components named for one field, the last of them annotated.
     *
     * @param items  the items of the page
     * @param first  how many items there are in all
     * @param second how many items there are in all, again
     * @param third  how many items there are in all, once more
     * @param <T>    the type of the items
     */
    @Introspected
    public record ThreeNamed<T>(List<T> items, @GraphQLName("total") int first, @GraphQLName("total") int second,
                                @RolesAllowed("ADMIN") @GraphQLName("total") int third) {
    }
}
