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

import graphql.language.AstPrinter
import graphql.language.FieldDefinition
import graphql.language.InputObjectTypeDefinition
import graphql.language.InputValueDefinition
import graphql.language.Node
import graphql.language.ObjectTypeDefinition
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry

import java.nio.file.Path

/**
 * The {@code @JsonbDateFormat} and {@code @JsonbNumberFormat} of JSON-B, which MicroProfile
 * GraphQL applies as it does {@code @DateFormat} and {@code @NumberFormat}, unless one of those
 * formats the same value.
 */
class MicroProfileJsonbFormatSpec extends CompilingSpec {

    private static final String API = '''
        package test;

        import java.math.BigDecimal;
        import java.time.LocalDate;
        import java.time.LocalDateTime;
        import java.util.List;
        import jakarta.json.bind.annotation.JsonbDateFormat;
        import jakarta.json.bind.annotation.JsonbNumberFormat;
        import org.eclipse.microprofile.graphql.*;

        @io.micronaut.core.annotation.Introspected
        class Hero {
            @JsonbDateFormat("MM/dd/yyyy")
            @Description("The last check-in")
            private LocalDate checkin;
            @JsonbNumberFormat(value = "ID-00000000")
            private Long idNumber;
            @JsonbNumberFormat(locale = "en-US")
            private Integer fans;
            @JsonbDateFormat("yyyy")
            private LocalDate founded;
            @JsonbDateFormat
            private LocalDate unformatted;

            public LocalDate getCheckin() { return checkin; }
            public void setCheckin(LocalDate checkin) { this.checkin = checkin; }
            public Long getIdNumber() { return idNumber; }
            public void setIdNumber(Long idNumber) { this.idNumber = idNumber; }
            public Integer getFans() { return fans; }
            public void setFans(Integer fans) { this.fans = fans; }
            @DateFormat("dd.MM.yyyy")
            public LocalDate getFounded() { return founded; }
            public void setFounded(LocalDate founded) { this.founded = founded; }
            public LocalDate getUnformatted() { return unformatted; }
            public void setUnformatted(LocalDate unformatted) { this.unformatted = unformatted; }
        }

        @GraphQLApi
        public class Api {
            @Query
            @Description("The last battle")
            @JsonbDateFormat(value = "HH:mm:ss dd-MM-yyyy", locale = "en-GB")
            public LocalDateTime battle() {
                return LocalDateTime.parse("2020-01-12T10:00:00");
            }

            @Query
            public String id(@JsonbNumberFormat("ID-00000000") Long id) {
                return String.valueOf(id);
            }

            @Query
            public List<String> coordinates(@JsonbNumberFormat(value = "00.0000000 longlat", locale = "en-GB") List<BigDecimal> coordinates) {
                return coordinates.stream().map(BigDecimal::toPlainString).toList();
            }

            @Query
            public String checkin(@JsonbDateFormat("yy dd MM") @DateFormat("MM/dd/yyyy") LocalDate date) {
                return date.toString();
            }

            @Query
            public List<String> track(@JsonbNumberFormat("00.0000000 'latlong'")
                                      List<@NumberFormat(value = "00.0000000 longlat", locale = "en-GB") BigDecimal> track) {
                return track.stream().map(BigDecimal::toPlainString).toList();
            }

            @Query
            public Hero hero() {
                Hero hero = new Hero();
                hero.setCheckin(LocalDate.parse("2019-09-09"));
                hero.setIdNumber(12345678L);
                hero.setFans(123456789);
                hero.setFounded(LocalDate.parse("1963-03-01"));
                hero.setUnformatted(LocalDate.parse("2000-01-01"));
                return hero;
            }

            @Mutation
            public Hero update(Hero hero) {
                return hero;
            }
        }
        '''

    void "a value with a JSON-B format is a string in the schema, described by its format"() {
        when:
        Path api = compile("test.Api", API)
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        description(registry, "Query", "battle") == "The last battle (HH:mm:ss dd-MM-yyyy en-GB)"
        type(registry, "Query", "battle") == "String"
        argument(registry, "id", "id").description.content == "ID-00000000"
        AstPrinter.printAst(argument(registry, "id", "id").type) == "String"
        argument(registry, "coordinates", "coordinates").description.content == "00.0000000 longlat en-GB"
        AstPrinter.printAst(argument(registry, "coordinates", "coordinates").type) == "[String]"

        and: "the format of MicroProfile GraphQL takes precedence"
        argument(registry, "checkin", "date").description.content == "MM/dd/yyyy"
        argument(registry, "track", "track").description.content == "00.0000000 longlat en-GB"

        and: "on the properties of a model class, for both types"
        ["Hero", "HeroInput"].every { name ->
            description(registry, name, "checkin") == "The last check-in (MM/dd/yyyy)" && type(registry, name, "checkin") == "String"
                    && description(registry, name, "idNumber") == "ID-00000000" && type(registry, name, "idNumber") == "String"
                    && description(registry, name, "fans") == "en-US" && type(registry, name, "fans") == "String"
                    && description(registry, name, "founded") == "dd.MM.yyyy" && type(registry, name, "founded") == "String"
                    && description(registry, name, "unformatted") == null && type(registry, name, "unformatted") == "Date"
        }
    }

    void "a value with a JSON-B format is formatted with its pattern and locale, and parsed from it"() {
        given:
        Path api = compile("test.Api", API)

        expect:
        query('{ battle id(id: "ID-00000042") coordinates(coordinates: ["-25.9268060 longlat", "28.2033940 longlat"]) }', api) ==
            [battle: "10:00:00 12-01-2020", id: "42", coordinates: ["-25.9268060", "28.2033940"]]

        and: "the format of MicroProfile GraphQL takes precedence"
        query('{ checkin(date: "01/13/2020") track(track: ["01.5000000 longlat"]) }', api) ==
            [checkin: "2020-01-13", track: ["1.5000000"]]

        and: "on the properties of a model class"
        query('{ hero { checkin idNumber fans founded unformatted } }', api) ==
            [hero: [checkin: "09/09/2019", idNumber: "ID-12345678", fans: "123,456,789", founded: "01.03.1963", unformatted: "2000-01-01"]]
        query('''mutation { update(hero: {checkin: "12/31/1999", idNumber: "ID-00000007", fans: "1,000", founded: "02.03.2004"}) {
            checkin idNumber fans founded } }''', api) ==
            [update: [checkin: "12/31/1999", idNumber: "ID-00000007", fans: "1,000", founded: "02.03.2004"]]
    }

    void "a JSON-B format on a value it does not format fails the build"() {
        when:
        compile("test.Api", '''
            package test;

            import jakarta.json.bind.annotation.JsonbNumberFormat;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                @JsonbNumberFormat("#")
                public String name() {
                    return "name";
                }
            }
            ''')

        then:
        RuntimeException e = thrown()
        e.message.contains("@JsonbNumberFormat of JSON-B formats a number")
    }

    private static Node field(TypeDefinitionRegistry registry, String type, String name) {
        def definition = registry.getType(type).orElseThrow()
        List<Node> fields = definition instanceof ObjectTypeDefinition
                ? ((ObjectTypeDefinition) definition).fieldDefinitions
                : ((InputObjectTypeDefinition) definition).inputValueDefinitions
        fields.find { it.name == name }
    }

    private static String description(TypeDefinitionRegistry registry, String type, String name) {
        field(registry, type, name).description?.content
    }

    private static String type(TypeDefinitionRegistry registry, String type, String name) {
        AstPrinter.printAst(field(registry, type, name).type)
    }

    private static InputValueDefinition argument(TypeDefinitionRegistry registry, String fieldName, String name) {
        ((FieldDefinition) field(registry, "Query", fieldName)).inputValueDefinitions.find { it.name == name }
    }
}
