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
 * A book, with the 10 scalar properties of the list benchmarks.
 *
 * @param id        the id
 * @param title     the title
 * @param pages     the number of pages
 * @param isbn      the ISBN
 * @param year      the year of publication
 * @param price     the price
 * @param rating    the average rating
 * @param language  the language code
 * @param available whether it is in stock
 * @param publisher the publisher
 * @param authorId  the id of the author, which the schema exposes as the author field
 */
@Introspected
public record Book(@GraphQLId @NonNull String id, @NonNull String title, int pages, @NonNull String isbn, int year,
                   double price, double rating, @NonNull String language, boolean available, @NonNull String publisher,
                   @GraphQLIgnore @NonNull String authorId) {

    private static final String[] LANGUAGES = {"en", "fr", "de"};

    /**
     * @param number the number of the book
     * @param author the id of its author
     * @return book {@code b<number>}, whose properties are computed from its number
     */
    static Book of(int number, String author) {
        return new Book("b" + number, "Book " + number, 100 + number, "978-0-" + (10000 + number), 1950 + number % 70,
                5.5 + number % 40, 1.0 + (number % 9) * 0.5, LANGUAGES[number % 3], number % 4 != 0,
                "Publisher " + number % 7, author);
    }
}
