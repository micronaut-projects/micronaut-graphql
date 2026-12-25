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
package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.Argument
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
// end::imports[]

// tag::clazz[]
@GraphQLApi
class ShelfApi : ShelfContract {

    @Query // repeated, as this project compiles with kapt
    override fun shelf(@Argument("first") limit: Int?): List<Book> { // <1>
        val shelf = listOf(Book("3", "Provenance", 447, "leckie"))
        return if (limit == null) shelf else shelf.take(limit)
    }

    @Field
    override fun label(@Source book: Book, upper: Boolean?): String =
        if (upper == true) book.title.uppercase() else book.title
}
// end::clazz[]
