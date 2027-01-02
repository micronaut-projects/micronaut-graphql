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
package io.micronaut.graphql.microprofile

import graphql.ExecutionResult

import java.nio.file.Path

/**
 * The classes of a model compiled by another module than the resolvers.
 */
class MicroProfileModelModuleSpec extends CompilingSpec {

    private static final String HERO = '''
        package test.model;

        import org.eclipse.microprofile.graphql.*;

        @io.micronaut.core.annotation.Introspected
        @Type("Superhero")
        public class Hero {
            @Ignore
            private String secret = "Bruce";
            private String alias = "Batman";
            private String city = "Gotham";
            private String suit = "Black";
            private String power = "Money";
            private Hero sidekick;

            public String getSecret() { return secret; }
            public void setSecret(String secret) { this.secret = secret; }

            @Name("codeName")
            public String getAlias() { return alias; }
            public void setAlias(String alias) { this.alias = alias; }

            public String getCity() { return city; }
            @Name("hometown")
            public void setCity(String city) { this.city = city; }

            @Ignore
            public String getSuit() { return suit; }
            public void setSuit(String suit) { this.suit = suit; }

            public String getPower() { return power; }
            @Ignore
            public void setPower(String power) { this.power = power; }

            public Hero getSidekick() { return sidekick; }
            public void setSidekick(Hero sidekick) { this.sidekick = sidekick; }
        }
        '''

    private static final String API = '''
        package test;

        import org.eclipse.microprofile.graphql.*;
        import test.model.Hero;

        @GraphQLApi
        public class Api {
            @Query
            public Hero hero() {
                Hero hero = new Hero();
                hero.setSidekick(new Hero());
                return hero;
            }

            @Mutation
            public String save(Hero hero) {
                return hero.getAlias() + "/" + hero.getCity() + "/" + hero.getSuit() + "/" + hero.getSecret();
            }
        }
        '''

    void "the schema names and leaves out the fields of a model compiled by another module as its introspection does"() {
        when: "the model is compiled by a module with Micronaut GraphQL for MicroProfile, and the resolvers by another"
        Path model = compile("test.model.Hero", HERO)
        Path api = withClassPath(model) { compile("test.Api", API) }
        String sdl = schema(api)

        then: "@Ignore and @Name apply where they are placed, as in the module that compiles the model"
        sdl.contains("type Superhero {\n  codeName: String\n  city: String\n  power: String\n  sidekick: Superhero\n}")
        sdl.contains("input HeroInput {\n  alias: String\n  hometown: String\n  suit: String\n  sidekick: HeroInput\n}")

        and: "the runtime reads and writes the properties the schema binds the fields to"
        query("{ hero { codeName city power sidekick { codeName } } }", model, api) ==
            [hero: [codeName: "Batman", city: "Gotham", power: "Money", sidekick: [codeName: "Batman"]]]
        query('mutation { save(hero: {alias: "Robin", hometown: "Bludhaven", suit: "Red"}) }', model, api) ==
            [save: "Robin/Bludhaven/Red/Bruce"]

        when: "an ignored field is queried"
        ExecutionResult result = execute("{ hero { secret suit } }", model, api)

        then:
        result.errors*.message.every { it.contains("Validation error") }
        result.errors.size() == 2
    }

    void "@Ignore leaves the field of a model compiled by a module without Micronaut GraphQL for MicroProfile out of the schema"() {
        when:
        Path model = compileWithoutMappers("test.model.Hero", HERO)
        Path api = withClassPath(model) { compile("test.Api", API) }
        String sdl = schema(api)

        then:
        !sdl.contains("secret")
        !sdl.contains("suit: String\n  power")
        execute("{ hero { secret } }", model, api).errors*.message.every { it.contains("Validation error") }
    }
}
