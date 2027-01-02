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
package example.kotlin

import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.annotation.JsonTypeName
import io.micronaut.graphql.client.annotation.GraphQLClient
import io.micronaut.graphql.client.annotation.GraphQLOperation
import io.micronaut.serde.annotation.Serdeable

/** A client that reads an interface of its service into sealed types of Kotlin. */
@GraphQLClient("/")
interface NodeClient {

    // page is no field of the service: the subtypes set it
    @GraphQLOperation("{ node { id ... on Book { related { id } } } }")
    fun sealedClass(): SealedNode?

    @GraphQLOperation("{ node { id } }")
    fun sealedInterface(): SealedItem?

    @GraphQLOperation("query Nodes { node { id } }")
    fun named(): SealedItem?
}

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
@Serdeable
sealed class SealedNode(val page: Int)

@JsonTypeName("Book")
@Serdeable
data class BookNode(val id: String, val related: List<SealedItem>?) : SealedNode(1)

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
@Serdeable
sealed interface SealedItem

@JsonTypeName("Book")
@Serdeable
data class BookItem(val id: String) : SealedItem
