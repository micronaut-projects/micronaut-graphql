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
package example.codefirst;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.NonNull;
import io.micronaut.graphql.binding.InputValue;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.List;

/**
 * An input class that is not final, whose fields have wildcards.
 */
@Introspected
public class BookFilter {

    private final List<? extends Genre> genres;
    private final InputValue<? extends LocalDate> since;

    public BookFilter(@Nullable List<? extends Genre> genres, @NonNull InputValue<? extends LocalDate> since) {
        this.genres = genres;
        this.since = since;
    }

    boolean accepts(Book book) {
        return (genres == null || genres.contains(book.genre()))
                && (since.isOmitted() || !book.published().isBefore(since.get()));
    }
}
