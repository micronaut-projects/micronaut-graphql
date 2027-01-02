// tag::imports[]
import { DefaultValue, Description, GraphQLApi, Name, NonNull, Query, Source } from "java:org.eclipse.microprofile.graphql";
import { Hero } from "./Hero";
import { Team } from "./Team";
// end::imports[]

// tag::clazz[]
@GraphQLApi
export class HeroApi {

    private readonly heroes = [
        new Hero("Iron Man", "Avengers"),
        new Hero("Wolverine", "X-Men")
    ];

    @Query
    @Description("Every hero")
    getAllHeroes(): Hero[] { // <1>
        return this.heroes;
    }

    @Query("superhero")
    find(@Name("name") @NonNull name: string): Hero | null {
        return this.heroes.find(hero => hero.name === name) ?? null;
    }

    team(@Source heroes: Hero[]): Team[] { // <2>
        return heroes.map(hero => new Team(hero.team));
    }

    @Query
    greet(@DefaultValue("Hello") greeting: string): string { // <3>
        return `${greeting}, heroes`;
    }
}
// end::clazz[]
