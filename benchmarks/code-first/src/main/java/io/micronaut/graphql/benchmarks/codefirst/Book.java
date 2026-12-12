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
package io.micronaut.graphql.benchmarks.codefirst;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.GraphQLIgnore;

/**
 * A book.
 *
 * @param id       the id
 * @param title    the title
 * @param pages    the number of pages
 * @param authorId the id of the author, which the schema exposes as the author field
 */
@Introspected
public record Book(@GraphQLId @NonNull String id, @NonNull String title, int pages, @GraphQLIgnore @NonNull String authorId) {
}
