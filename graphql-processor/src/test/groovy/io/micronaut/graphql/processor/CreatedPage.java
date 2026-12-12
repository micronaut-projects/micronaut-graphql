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

import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.Introspected;

import java.util.List;

/**
 * A precompiled generic record, as a library ships one, whose primary constructor is a
 * {@code @Creator} factory without parameters.
 *
 * @param items the items of the page
 * @param total how many items there are in all
 * @param <T> the type of the items
 */
@Introspected
public record CreatedPage<T>(List<T> items, int total) {

    /**
     * @param <T> the type of the items
     * @return a page without items
     */
    @Creator
    public static <T> CreatedPage<T> empty() {
        return new CreatedPage<>(List.of(), 0);
    }
}
