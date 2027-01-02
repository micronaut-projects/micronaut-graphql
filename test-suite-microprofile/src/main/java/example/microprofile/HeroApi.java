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
package example.microprofile;

import org.eclipse.microprofile.graphql.DefaultValue;
import org.eclipse.microprofile.graphql.Description;
import org.eclipse.microprofile.graphql.GraphQLApi;
import org.eclipse.microprofile.graphql.GraphQLException;
import org.eclipse.microprofile.graphql.Mutation;
import org.eclipse.microprofile.graphql.Name;
import org.eclipse.microprofile.graphql.NonNull;
import org.eclipse.microprofile.graphql.Query;
import org.eclipse.microprofile.graphql.Source;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

@GraphQLApi
public class HeroApi {

    static final AtomicInteger TEAM_BATCHES = new AtomicInteger();

    private static final Map<String, String> TEAMS = Map.of("1", "Avengers", "2", "X-Men");

    private final List<Hero> heroes = new CopyOnWriteArrayList<>(List.of(
        new Hero("1", "Iron Man", "Tony Stark", Power.FLIGHT),
        new Hero("2", "Professor X", "Charles Xavier", Power.TELEPATHY)));

    @Query
    @Description("Every hero")
    public List<Hero> getAllHeroes() {
        return heroes;
    }

    @Query("superhero")
    public Hero find(@Name("name") @NonNull String name) {
        return heroes.stream().filter(hero -> hero.getName().equals(name)).findFirst().orElse(null);
    }

    @Query
    @Name("heroCount")
    public int count() {
        return heroes.size();
    }

    @Query
    public List<Hero> heroesWithPower(@DefaultValue("TELEPATHY") Power power) {
        return heroes.stream().filter(hero -> hero.getPower() == power).toList();
    }

    @Query
    public String greet(@DefaultValue("Hello \"you\"") String greeting, @DefaultValue("2") int times) {
        return String.join(" ", java.util.Collections.nCopies(times, greeting));
    }

    @Query
    public String sighting(Sighting sighting) {
        return sighting.toString();
    }

    @Query
    public boolean isReady() {
        return true;
    }

    @Mutation
    public String setStatus(@Name("status") String status) {
        return "status " + status;
    }

    @Mutation
    public Badge saveBadge(@Name("badge") Badge badge) {
        return badge;
    }

    @Mutation
    public Draft saveDraft(@Name("draft") Draft draft) {
        // the note is read from the input, which the result leaves out, and the owner is set here
        draft.setTitle(draft.getTitle() + " (" + draft.getNote() + ")");
        draft.setOwner("Jarvis");
        return draft;
    }

    @Query
    public String getCurrentLocation(@Name("hero") @Source Hero hero) {
        return hero.getName() + " is in " + (hero.getPower() == Power.FLIGHT ? "the sky" : "Westchester");
    }

    @Mutation
    public Hero createHero(@Name("hero") @NonNull HeroInput input) {
        Hero hero = new Hero(String.valueOf(heroes.size() + 1), input.name(), null, input.power());
        heroes.add(hero);
        return hero;
    }

    public int powerLevel(@Source Hero hero) {
        return hero.getName().length();
    }

    @Name("team")
    public List<Team> teams(@Source List<Hero> heroes) {
        TEAM_BATCHES.incrementAndGet();
        return heroes.stream().map(hero -> new Team(TEAMS.getOrDefault(hero.getId(), "Solo"))).toList();
    }

    @Query
    public List<String> callSigns(@Source List<Hero> heroes) {
        return heroes.stream().map(hero -> hero.getName().toUpperCase(java.util.Locale.ROOT)).toList();
    }

    @Query
    public String rival(@Source @io.micronaut.graphql.annotation.Argument("opponent") Hero hero) {
        return hero.getName() + "'s rival";
    }

    @Query
    public int setCount() {
        return heroes.size();
    }

    @Query
    public Hero villain(@Name("name") String name) throws UnknownHeroException {
        throw new UnknownHeroException(name + " is not a hero");
    }

    @Query
    public Hero sidekick(@Name("name") String name) {
        throw new IllegalStateException("The sidekick database is down");
    }

    @Query
    public List<String> heroNames() throws GraphQLException {
        throw new GraphQLException("Failed to find one or more heroes", java.util.Arrays.asList("Iron Man", null, "Hulk"));
    }

    public String getMotto(@Source(name = "catchphrase") Hero hero) {
        return "I am " + hero.getName();
    }
}
