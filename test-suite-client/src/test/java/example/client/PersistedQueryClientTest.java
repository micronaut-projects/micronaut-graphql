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

import io.micronaut.context.annotation.Property;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Automatic persisted queries of a document that {@code __typename} is added to: the stub service
 * refuses a hash that is not that of the document it is sent with.
 */
@Property(name = "graphql.client.automatic-persisted-queries", value = "true")
@MicronautTest
class PersistedQueryClientTest {

    @Inject
    StoreClient client;

    @Test
    void theHashIsThatOfTheSentText() {
        List<Item> items = List.of(new Item.BookItem("Excession"), new Item.FilmItem(90));
        // the first call registers the document, the second sends the hash only
        assertEquals(items, client.items());
        assertEquals(items, client.items());
    }
}
