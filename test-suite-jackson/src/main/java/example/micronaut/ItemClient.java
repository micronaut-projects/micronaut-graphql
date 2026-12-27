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
package example.micronaut;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.annotation.JsonTypeName;
import io.micronaut.core.annotation.ReflectiveAccess;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.serde.annotation.Serdeable;
import io.micronaut.serde.config.naming.SnakeCaseStrategy;

import java.util.Map;

/**
 * A client that Jackson Databind reads the values of an interface for, by the {@code __typename}
 * that the processor adds to the operations.
 */
@GraphQLClient(value = "/", path = "/echo/item", schema = "item.graphqls")
public interface ItemClient {

    /**
     * @return an item, of the class that its type name tells
     */
    @GraphQLOperation("{ item { title } }")
    Item item();

    /**
     * @return a book, whose class inherits that it is read by the type name
     */
    @GraphQLOperation("{ book { title } }")
    Book book();

    /**
     * @return a box, whose class has a naming strategy that Jackson Databind does not use
     */
    @GraphQLOperation("{ box { ... on Box { topItem { title } } } }")
    Item box();

    /**
     * @return a box, under the names that Micronaut Serialization gives its properties
     */
    @GraphQLOperation("{ box { ... on Box { top_item: topItem { title } } } }")
    Item snakeCaseBox();

    /**
     * @return a book that has its type name as a property
     */
    @GraphQLOperation("{ book { title } }")
    NamedBook namedBook();

    /**
     * @return a library, whose property says how the values of its map are read
     */
    @GraphQLOperation("{ shelf { first { title } } item { title } }")
    Library library();

    /**
     * An item.
     */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
    @JsonSubTypes({
        @JsonSubTypes.Type(value = Book.class, name = "Book"),
        @JsonSubTypes.Type(value = Box.class, name = "Box")
    })
    @Serdeable
    sealed interface Item permits Book, Box {
    }

    /**
     * A book.
     *
     * @param title the title
     */
    @Serdeable
    @ReflectiveAccess
    record Book(String title) implements Item {
    }

    /**
     * A book that has its type name.
     *
     * @param type  the type name
     * @param title the title
     */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "__typename", visible = true)
    @JsonTypeName("Book")
    @Serdeable
    @ReflectiveAccess
    record NamedBook(@JsonProperty("__typename") String type, String title) {
    }

    /**
     * A library.
     *
     * @param shelf the items on its shelf, by their places
     */
    @Serdeable
    @ReflectiveAccess
    record Library(@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename") Map<String, Listed> shelf) {
    }

    /**
     * What a library lists.
     */
    @JsonSubTypes(@JsonSubTypes.Type(value = ListedBook.class, name = "Book"))
    @Serdeable
    interface Listed {
    }

    /**
     * A book that a library lists.
     *
     * @param title the title
     */
    @Serdeable
    @ReflectiveAccess
    record ListedBook(String title) implements Listed {
    }

    /**
     * A box, of a class that applications with either JSON mapper share.
     *
     * @param topItem the item on top: {@code topItem} for Jackson Databind, and {@code top_item} for
     *                Micronaut Serialization
     */
    @Serdeable(naming = SnakeCaseStrategy.class)
    @ReflectiveAccess
    record Box(Item topItem) implements Item {
    }
}
