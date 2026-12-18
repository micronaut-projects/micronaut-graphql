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

import graphql.language.AstPrinter;
import graphql.language.EnumValue;
import graphql.language.InputValueDefinition;
import graphql.language.IntValue;
import graphql.language.ObjectTypeDefinition;
import graphql.language.StringValue;
import graphql.schema.idl.SchemaParser;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.test.GraphQLTester;
import io.micronaut.json.JsonMapper;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class MicroProfileGraphQLTest {

    @Inject
    GraphQLTester tester;

    @Test
    void queriesAreNamedAsMicroProfileGraphQLNamesThem() {
        GraphQLTester.Response response = tester.document("""
            { allHeroes { name alias } superhero(name: "Iron Man") { id power } heroCount }
            """).execute();

        response.path("allHeroes[0]").entity(Map.class).isEqualTo(Map.of("name", "Iron Man", "alias", "Tony Stark"));
        response.path("superhero.id").entity(String.class).isEqualTo("1");
        response.path("superhero.power").entity(String.class).isEqualTo("FLIGHT");
        response.path("heroCount").entity(Integer.class).isEqualTo(2);
    }

    @Test
    void sourceMethodsAreFieldsOfTheirSourceType() {
        HeroApi.TEAM_BATCHES.set(0);

        tester.document("{ allHeroes { powerLevel catchphrase team { name } } }").execute()
            .path("allHeroes").entityList(Map.class).containsExactly(
                Map.of("powerLevel", 8, "catchphrase", "I am Iron Man", "team", Map.of("name", "Avengers")),
                Map.of("powerLevel", 11, "catchphrase", "I am Professor X", "team", Map.of("name", "X-Men")));
        // a list of sources is loaded once for all the heroes
        assertEquals(1, HeroApi.TEAM_BATCHES.get());
    }

    @Test
    void argumentsHaveTheirDefaultValues() {
        GraphQLTester.Response response = tester.document("{ heroesWithPower { name } greet }").execute();

        response.path("heroesWithPower[0].name").entity(String.class).isEqualTo("Professor X");
        response.path("greet").entity(String.class).isEqualTo("Hello \"you\" Hello \"you\"");
        tester.document("{ greet(greeting: \"Hi\", times: 1) }").execute()
            .path("greet").entity(String.class).isEqualTo("Hi");
    }

    @Test
    void anInputFieldWithASimpleDefaultTakesItWhenOmittedOrNull() {
        tester.document("{ sighting(sighting: {}) }").execute()
            .path("sighting").entity(String.class).isEqualTo("Gotham|3|FLIGHT|2020-01-31");
        // as MicroProfile GraphQL binds it, an explicit null takes the default value
        tester.document("{ sighting(sighting: {city: null, heroes: null, power: null, date: null}) }").execute()
            .path("sighting").entity(String.class).isEqualTo("Gotham|3|FLIGHT|2020-01-31");
        tester.document("{ sighting(sighting: {city: \"Metropolis\", heroes: 1, power: STRENGTH, date: \"2021-02-03\"}) }").execute()
            .path("sighting").entity(String.class).isEqualTo("Metropolis|1|STRENGTH|2021-02-03");
    }

    @Inject
    JsonMapper jsonMapper;

    @Test
    void micronautSerializationDeserializesAClassWithSimpleDefaultsAndGivesAMissingPropertyTheDefault() throws IOException {
        assertEquals("Gotham|3|FLIGHT|2020-01-31", jsonMapper.readValue("{}", Argument.of(Sighting.class)).toString());
        assertEquals("Metropolis|3|FLIGHT|2020-01-31",
            jsonMapper.readValue("{\"city\":\"Metropolis\"}", Argument.of(Sighting.class)).toString());
    }

    @Test
    void accessorPrefixesAreLeftOutOfOperationNames() {
        tester.document("{ ready }").execute().path("ready").entity(Boolean.class).isEqualTo(true);
        tester.document("mutation { status(status: \"busy\") }").execute()
            .path("status").entity(String.class).isEqualTo("status busy");
    }

    @Test
    void aQueryWithASourceIsARootFieldAndAFieldOfTheSourceType() {
        tester.document("{ currentLocation(hero: { name: \"Storm\", power: FLIGHT }) }").execute()
            .path("currentLocation").entity(String.class).isEqualTo("Storm is in the sky");
        tester.document("{ allHeroes { currentLocation } }").execute()
            .path("allHeroes[1].currentLocation").entity(String.class).isEqualTo("Professor X is in Westchester");
    }

    @Test
    void aQueryWithAListOfSourcesIsARootFieldAndABatchedFieldOfTheSourceType() {
        tester.document("{ callSigns(heroes: [{ name: \"Storm\", power: FLIGHT }, { name: \"Jean\", power: TELEPATHY }]) }").execute()
            .path("callSigns").entityList(String.class).containsExactly("STORM", "JEAN");
        // another test may add a hero after the first two
        GraphQLTester.Response heroes = tester.document("{ allHeroes { callSigns } }").execute();
        heroes.path("allHeroes[0].callSigns").entity(String.class).isEqualTo("IRON MAN");
        heroes.path("allHeroes[1].callSigns").entity(String.class).isEqualTo("PROFESSOR X");
    }

    @Test
    void theRootFieldOfAQueryWithASourceTakesItUnderTheNameOfItsArgument() {
        tester.document("{ rival(opponent: { name: \"Storm\", power: FLIGHT }) }").execute()
            .path("rival").entity(String.class).isEqualTo("Storm's rival");
    }

    @Test
    void aQueryNamedAsASetterKeepsItsName() {
        tester.document("{ setCount }").execute()
            .path("setCount").entity(Integer.class).isEqualTo(2);
    }

    @Test
    void aClassIsAnObjectTypeAndAnInputTypeNamedApart() {
        GraphQLTester.Response response = tester.document("""
            mutation { saveDraft(draft: { title: "Plan", note: "secret", label: "draft" }) { title owner caption } }
            """).execute();

        // the note is an input field only, the owner an output field only, and the label is
        // renamed in the output type only, by @Name on its getter
        response.path("saveDraft").entity(Map.class)
            .isEqualTo(Map.of("title", "Plan (secret)", "owner", "Jarvis", "caption", "draft"));
        tester.document("{ __type(name: \"Sketch\") { fields { name } } }").execute()
            .path("__type.fields").entityList(Map.class)
            .containsExactly(Map.of("name", "title"), Map.of("name", "owner"), Map.of("name", "caption"));
        tester.document("{ __type(name: \"SketchDraft\") { inputFields { name } } }").execute()
            .path("__type.inputFields").entityList(Map.class)
            .containsExactly(Map.of("name", "title"), Map.of("name", "note"), Map.of("name", "label"));
    }

    @Test
    void aConstructorParameterTakesTheInputNameOfItsSetter() {
        tester.document("mutation { saveBadge(badge: { codeIn: \"X1\" }) { code } }").execute()
            .path("saveBadge.code").entity(String.class).isEqualTo("X1");
        tester.document("{ __type(name: \"BadgeInput\") { inputFields { name } } }").execute()
            .path("__type.inputFields").entityList(Map.class).containsExactly(Map.of("name", "codeIn"));
    }

    @Test
    void mutationsTakeNamedInputTypes() {
        tester.document("mutation { createHero(hero: { name: \"Storm\", power: FLIGHT }) { name power } }").execute()
            .path("createHero").entity(Map.class).isEqualTo(Map.of("name", "Storm", "power", "FLIGHT"));
    }

    @Test
    void ignoredPropertiesAreNotInTheSchema() {
        tester.document("{ allHeroes { secret } }").execute()
            .errors().expect(error -> "ValidationError".equals(error.classification()));
    }

    @Test
    void theSchemaHasTheNamesAndDescriptionsOfTheAnnotations() throws IOException {
        String schema;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("META-INF/micronaut/graphql/generated/microprofile/schema.graphqls")) {
            schema = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        for (String expected : List.of(
                "\"A hero, with powers\"\ntype Superhero {",
                "\"Every hero\"\n  allHeroes: [Superhero]",
                "input NewHero {",
                "enum Superpower {",
                "  id: ID\n",
                "  name: String!\n",
                "superhero(name: String!): Superhero",
                "currentLocation(hero: HeroInput): String",
                "callSigns(heroes: [HeroInput]): [String]",
                "rival(opponent: HeroInput): String",
                "saveDraft(draft: SketchDraft): Sketch",
                "heroesWithPower(power: Superpower",
                "greet(greeting: String")) {
            assertTrue(schema.contains(expected), () -> expected + " in\n" + schema);
        }
        assertTrue(!schema.contains("secret"), schema);

        ObjectTypeDefinition query = new SchemaParser().parse(schema).getType("Query", ObjectTypeDefinition.class).orElseThrow();
        assertEquals("TELEPATHY", ((EnumValue) argument(query, "heroesWithPower", "power").getDefaultValue()).getName());
        assertEquals("Hello \"you\"", ((StringValue) argument(query, "greet", "greeting").getDefaultValue()).getValue());
        assertEquals(2, ((IntValue) argument(query, "greet", "times").getDefaultValue()).getValue().intValue());
        assertEquals("Superpower", AstPrinter.printAst(argument(query, "heroesWithPower", "power").getType()));
        assertEquals("String", AstPrinter.printAst(argument(query, "greet", "greeting").getType()));
        assertEquals("Int", AstPrinter.printAst(argument(query, "greet", "times").getType()));
    }

    private static InputValueDefinition argument(ObjectTypeDefinition type, String field, String name) {
        return type.getFieldDefinitions().stream().filter(f -> f.getName().equals(field)).findFirst().orElseThrow()
                .getInputValueDefinitions().stream().filter(a -> a.getName().equals(name)).findFirst().orElseThrow();
    }
}
