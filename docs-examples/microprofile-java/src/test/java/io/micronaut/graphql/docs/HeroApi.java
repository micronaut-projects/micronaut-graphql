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
package io.micronaut.graphql.docs;

// tag::imports[]
import org.eclipse.microprofile.graphql.DefaultValue;
import org.eclipse.microprofile.graphql.Description;
import org.eclipse.microprofile.graphql.GraphQLApi;
import org.eclipse.microprofile.graphql.Name;
import org.eclipse.microprofile.graphql.NonNull;
import org.eclipse.microprofile.graphql.Query;
import org.eclipse.microprofile.graphql.Source;

import java.util.List;
// end::imports[]

// tag::clazz[]
@GraphQLApi
public class HeroApi {

    private final List<Hero> heroes = List.of(
            new Hero("Iron Man", "Avengers"),
            new Hero("Wolverine", "X-Men"));

    @Query
    @Description("Every hero")
    public List<Hero> getAllHeroes() { // <1>
        return heroes;
    }

    @Query("superhero")
    public Hero find(@Name("name") @NonNull String name) {
        return heroes.stream().filter(hero -> hero.name().equals(name)).findFirst().orElse(null);
    }

    public List<Team> team(@Source List<Hero> heroes) { // <2>
        return heroes.stream().map(hero -> new Team(hero.team())).toList();
    }

    @Query
    public String greet(@DefaultValue("Hello") String greeting) { // <3>
        return greeting + ", heroes";
    }
}
// end::clazz[]
