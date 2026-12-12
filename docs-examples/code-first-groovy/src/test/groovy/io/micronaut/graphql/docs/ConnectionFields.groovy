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

import groovy.transform.CompileStatic
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.pagination.Connection
import io.micronaut.graphql.pagination.Edge
import io.micronaut.graphql.pagination.PageInfo
import org.jspecify.annotations.NonNull

/**
 * Resolves the fields of BookConnection and BookEdge, which the properties of Connection and Edge resolve at runtime.
 * Only needed under the Groovy compiler: Micronaut's Groovy AST (micronaut-inject-groovy 5.3) gives no bean
 * properties for a generic record of a library, such as Connection and Edge, so without these methods the processor
 * finds no property that resolves the fields. Delete it once that is fixed.
 */
@GraphQLApi
@CompileStatic
class ConnectionFields {

    @Field(type = "BookConnection")
    @NonNull List<@NonNull Edge<Book>> edges(@Source Connection<Book> connection) {
        connection.edges()
    }

    @Field(type = "BookConnection")
    @NonNull PageInfo pageInfo(@Source Connection<Book> connection) {
        connection.pageInfo()
    }

    @Field(type = "BookEdge")
    @NonNull Book node(@Source Edge<Book> edge) {
        edge.node()
    }

    @Field(type = "BookEdge")
    @NonNull String cursor(@Source Edge<Book> edge) {
        edge.cursor()
    }
}
