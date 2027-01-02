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
import org.eclipse.microprofile.graphql.DefaultValue
import org.eclipse.microprofile.graphql.Description
import org.eclipse.microprofile.graphql.GraphQLApi
import org.eclipse.microprofile.graphql.Name
import org.eclipse.microprofile.graphql.Query
import org.eclipse.microprofile.graphql.Source
// end::imports[]

// tag::clazz[]
@GraphQLApi
class HeroApi {

    private val heroes = listOf(
        Hero("Iron Man", "Avengers"),
        Hero("Wolverine", "X-Men"))

    @Query
    @Description("Every hero")
    fun getAllHeroes(): List<Hero> = heroes // <1>

    @Query("superhero")
    fun find(@Name("name") name: String): Hero? = heroes.find { it.name == name }

    fun team(@Source heroes: List<Hero>): List<Team> = heroes.map { Team(it.team) } // <2>

    @Query
    fun greet(@DefaultValue("Hello") greeting: String): String = "$greeting, heroes" // <3>
}
// end::clazz[]
