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

import io.micronaut.graphql.annotation.GraphQLScalar;

/**
 * A shelf of the catalog.
 */
public final class Shelf {

    private Shelf() {
    }

    /**
     * The mark of a book on a shelf, mapped to a scalar that has the simple name of this nested
     * class, as {@link Class#getSimpleName()} gives it.
     *
     * @param aisle  the letter of the aisle
     * @param number the number of the book in the aisle
     */
    @GraphQLScalar
    public record Mark(String aisle, int number) {
    }
}
