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

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.micronaut.core.annotation.ReflectiveAccess;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;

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
     * An item.
     */
    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
    @JsonSubTypes(@JsonSubTypes.Type(value = Book.class, name = "Book"))
    sealed interface Item permits Book {
    }

    /**
     * A book.
     *
     * @param title the title
     */
    @ReflectiveAccess
    record Book(String title) implements Item {
    }
}
