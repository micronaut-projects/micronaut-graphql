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
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Precompiled generic records whose components {@code @GraphQLName} names for the field of
 * another component.
 */
public final class NamedPages {

    private NamedPages() {
    }

    /**
     * The named component first.
     *
     * @param items the items of the page
     * @param count the count, as text, named {@code total}
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    @Introspected
    public record NamedFirst<T>(List<T> items, @GraphQLName("total") String count, int total) {
    }

    /**
     * The named component last.
     *
     * @param items the items of the page
     * @param total how many items there are in all
     * @param count the count, as text, named {@code total}
     * @param <T>   the type of the items
     */
    @Introspected
    public record NamedLast<T>(List<T> items, int total, @GraphQLName("total") String count) {
    }

    /**
     * A named component that the introspection excludes, so that the field is read from the
     * component of its name.
     *
     * @param items the items of the page
     * @param count the count, as text, named {@code total}
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    @Introspected(excludes = "count")
    public record NamedExcluded<T>(List<T> items, @GraphQLName("total") String count, int total) {
    }

    /**
     * A page that has no introspection of its own, which another class may declare: that
     * introspection reads the int count for the field total, and the fetcher without it the String
     * total.
     *
     * @param items the items of the page
     * @param count how many items there are in all
     * @param total the total as text
     * @param <T>   the type of the items
     */
    public record ExternallyNamed<T>(List<T> items, int count, String total) {
        @Override
        @GraphQLName("total")
        public int count() {
            return count;
        }

        @Override
        @GraphQLName("quantity")
        public String total() {
            return total;
        }
    }

    /**
     * A page whose accessors alone name its components, which its introspection, generated without
     * annotation metadata, does not carry: the field total reads the component total.
     *
     * @param items the items of the page
     * @param count the count of the items on the page
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    @Introspected(annotationMetadata = false)
    public record AccessorNamed<T>(List<T> items, String count, int total) {
        @Override
        @GraphQLName("total")
        public String count() {
            return count;
        }

        @Override
        @GraphQLName("quantity")
        public int total() {
            return total;
        }
    }

    /**
     * Two components named for the same field.
     *
     * @param items the items of the page
     * @param count how many items there are in all
     * @param sum   how many items there are in all, again
     * @param <T>   the type of the items
     */
    @Introspected
    public record NamedTwice<T>(List<T> items, @GraphQLName("total") int count, @GraphQLName("total") int sum) {
    }

    /**
     * A page that {@code @GraphQLName} names, rather than its components.
     *
     * @param items the items of the page
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    @Introspected
    @GraphQLName("BookPage")
    public record NamedPage<T>(List<T> items, int total) {
    }

    /**
     * A named page with a component that has a name of its own.
     *
     * @param items the items of the page
     * @param count how many items there are in all, named {@code total}
     * @param <T>   the type of the items
     */
    @Introspected
    @GraphQLName("BookPage")
    public record NamedPageAndComponent<T>(List<T> items, @GraphQLName("total") int count) {
    }

    /**
     * A page whose class, rather than its components, is marked nullable.
     *
     * @param items the items of the page
     * @param total how many items there are in all
     * @param <T>   the type of the items
     */
    @Introspected
    @Nullable
    public record NullablePage<T>(List<T> items, int total) {
    }
}
