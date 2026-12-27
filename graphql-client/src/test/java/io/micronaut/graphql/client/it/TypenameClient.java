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
package io.micronaut.graphql.client.it;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonTypeName;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.serde.annotation.Serdeable;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * One operation for each kind of document that the processor adds {@code __typename} to.
 */
@GraphQLClient(value = "/", schema = "typename.graphqls")
public interface TypenameClient {

    @GraphQLOperation("{ node { id } }")
    @Nullable Item missing();

    @GraphQLOperation("{ thing { ... on Book { __typename id } ... on Film { id } } }")
    @Nullable Item missingForOneType();

    @GraphQLOperation("query ($named: Boolean!) { node { id __typename @include(if: $named) } }")
    @Nullable Item underACondition(boolean named);

    @GraphQLOperation("{ node { id } }")
    @Nullable OpenItem subtypesNotKnown();

    @GraphQLOperation("{ node { ...Fields } } fragment Fields on Node { id }")
    @Nullable Item besideAFragment();

    @GraphQLOperation("{ node { id } node { ... on Book { title } } }")
    @Nullable Item selectedTwice();

    @GraphQLOperation("{ things { ... on Book { id } ... on Film { id } } }")
    List<Item> elements();

    @GraphQLOperation("{ shelf { ...Fields } } fragment Fields on Shelf { item { id } }")
    Shelf nestedInAFragment();

    @GraphQLOperation("{ left: shelf { ...Fields } right: shelf { ...Fields } } fragment Fields on Shelf { item { id } }")
    Shelves inAFragmentThatAStrictClassReadsToo();

    @GraphQLOperation("{ node { near { id } } }")
    @Nullable NearItem sharedByAStrictSubtype();

    @GraphQLOperation("{ node { __typename: kind near { id } } }")
    @Nullable KindItem belowAnAliasThatNamesAnotherSubtype();

    @GraphQLOperation("{ shelf { item { id } } node { id } }")
    Catalog valuesOfAMap();

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
    @Serdeable
    sealed interface Item {
    }

    @Serdeable
    @JsonTypeName("Book")
    record BookItem(String id, @Nullable String title) implements Item {
    }

    @Serdeable
    @JsonTypeName("Film")
    record FilmItem(String id) implements Item {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
    @Serdeable
    interface OpenItem {
    }

    @Serdeable
    @JsonTypeName("Book")
    record OpenBook(String id) implements OpenItem {
    }

    @Serdeable
    @JsonTypeName("Film")
    record OpenFilm(String id) implements OpenItem {
    }

    // refuses the type name, so nothing is added for it
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
    @JsonIgnoreProperties(ignoreUnknown = false)
    @Serdeable
    record StrictBook(String id) {
    }

    @Serdeable
    record StrictShelf(@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename") StrictBook item) {
    }

    @Serdeable
    record Shelf(@Nullable Item item) {
    }

    @Serdeable
    record StrictMap(@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename") Map<String, StrictBook> items) {
    }

    // refuses others too, as Micronaut Serialization takes it
    @JsonIgnoreProperties("title")
    @Serdeable
    class StrictOpenBook {

        private String id;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }
    }

    @Serdeable
    record StrictPlainMap(Map<String, StrictOpenBook> items) {
    }

    @Serdeable
    record StrictBookShelf(@Nullable StrictBook item) {
    }

    @Serdeable
    record Shelves(Shelf left, StrictBookShelf right) {
    }

    @JsonSubTypes({@JsonSubTypes.Type(value = ListedBook.class, name = "Book"), @JsonSubTypes.Type(value = ListedFilm.class, name = "Film")})
    @Serdeable
    interface ListedItem {
    }

    @Serdeable
    record ListedBook(String id) implements ListedItem {
    }

    @Serdeable
    record ListedFilm(String id) implements ListedItem {
    }

    @Serdeable
    record Catalog(@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename") Map<String, ListedItem> shelf) {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
    @Serdeable
    sealed interface NearItem {
    }

    @Serdeable
    @JsonTypeName("Book")
    record NearBook(Item near) implements NearItem {
    }

    @Serdeable
    @JsonTypeName("Film")
    record NearFilm(StrictOpenBook near) implements NearItem {
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
    @Serdeable
    sealed interface KindItem {
    }

    @Serdeable
    @JsonTypeName("Book")
    record KindBook() implements KindItem {
    }

    @Serdeable
    @JsonTypeName("Film")
    record KindFilm() implements KindItem {
    }

    @Serdeable
    @JsonTypeName("paper")
    record KindPaper(Item near) implements KindItem {
    }
}
