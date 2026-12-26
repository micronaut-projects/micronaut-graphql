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

import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.pagination.Connection

@Introspected
data class Event(val name: String)

/**
 * Returns a connection, whose types are Java records from a library.
 */
@GraphQLApi
open class PageApi {

    @Query
    open fun events(first: Int): Connection<Event> {
        val events = listOf(Event("Opening"), Event("Talk"), Event("Closing"))
        return Connection.of(events.take(first), { it.name.lowercase() }, first < events.size, false)
    }
}
