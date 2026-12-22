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

import io.micronaut.core.annotation.NonNull;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.convert.TypeConverterRegistrar;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Takes and returns {@link Keywords}, which iterate, and {@link Sizes}, a map, as values of the
 * built-in String scalar: their text is written with {@code toString()} and read by type converters.
 */
@GraphQLApi
public class EditionApi {

    @Query
    public @NonNull Keywords keywords(@NonNull Keywords words) {
        return words;
    }

    @Query
    public @NonNull Sizes sizes(@NonNull Sizes of) {
        return of;
    }

    @Query
    public @NonNull List<@NonNull Keywords> reversed(@NonNull List<@NonNull Keywords> all) {
        return all.reversed();
    }

    @Query
    public @NonNull String edition(@NonNull EditionInput input) {
        return input.keywords().separator() + " " + input.sizes().unit();
    }

    /**
     * The keywords of each book, by the book.
     *
     * @param books the books
     * @return the keywords
     */
    @Field
    @Batched
    public @NonNull Map<Book, @NonNull Keywords> keywords(@Source List<Book> books) {
        return books.stream().collect(Collectors.toMap(Function.identity(), book -> new Keywords(book.tags(), '|')));
    }

    /**
     * The sizes of each book, in the order of the books.
     *
     * @param books the books
     * @return the sizes
     */
    @Field
    @Batched
    public @NonNull List<@NonNull Sizes> sizes(@Source List<Book> books) {
        return books.stream().map(book -> new Sizes(Map.of("title", book.title().length()), "letters")).toList();
    }

    /**
     * Reads the text of the values that a client sends.
     */
    @Singleton
    static class TextConverters implements TypeConverterRegistrar {

        @Override
        public void register(MutableConversionService conversionService) {
            conversionService.addConverter(String.class, Keywords.class, Keywords::parse);
            conversionService.addConverter(String.class, Sizes.class, Sizes::parse);
        }
    }
}
