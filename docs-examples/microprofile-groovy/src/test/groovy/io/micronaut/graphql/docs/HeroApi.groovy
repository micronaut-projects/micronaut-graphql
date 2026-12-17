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
import groovy.transform.CompileStatic
import org.eclipse.microprofile.graphql.DefaultValue
import org.eclipse.microprofile.graphql.Description
import org.eclipse.microprofile.graphql.GraphQLApi
import org.eclipse.microprofile.graphql.Name
import org.eclipse.microprofile.graphql.NonNull
import org.eclipse.microprofile.graphql.Query
import org.eclipse.microprofile.graphql.Source
// end::imports[]

// tag::clazz[]
@GraphQLApi
@CompileStatic
class HeroApi {

    private final List<Hero> heroes = [
            new Hero("Iron Man", "Avengers"),
            new Hero("Wolverine", "X-Men")].asImmutable()

    @Query
    @Description("Every hero")
    List<Hero> getAllHeroes() { // <1>
        heroes
    }

    @Query("superhero")
    Hero find(@Name("name") @NonNull String name) {
        heroes.find { it.name() == name }
    }

    List<Team> team(@Source List<Hero> heroes) { // <2>
        heroes.collect { new Team(it.team()) }
    }

    @Query
    String greet(@DefaultValue("Hello") String greeting) { // <3>
        "$greeting, heroes"
    }
}
// end::clazz[]
