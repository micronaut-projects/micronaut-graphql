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
package example.client;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.micronaut.serde.annotation.Serdeable;

/**
 * A book or a film of the stub service, read by its {@code __typename}.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
@JsonSubTypes({
    @JsonSubTypes.Type(value = Item.BookItem.class, name = "Book"),
    @JsonSubTypes.Type(value = Item.FilmItem.class, name = "Film")
})
@Serdeable
public sealed interface Item {

    /**
     * A book.
     *
     * @param title the title
     */
    @Serdeable
    record BookItem(String title) implements Item {
    }

    /**
     * A film.
     *
     * @param minutes the running time
     */
    @Serdeable
    record FilmItem(int minutes) implements Item {
    }
}
