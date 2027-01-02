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

import java.nio.file.Files
import java.nio.file.Path

/**
 * The {@code @JsonbDateFormat} and {@code @JsonbNumberFormat} of JSON-B, which MicroProfile
 * GraphQL applies as it does {@code @DateFormat} and {@code @NumberFormat}, unless one of those
 * formats the same value: as Micronaut Serialization, which the tests have on their annotation
 * processor path, maps them, as it does the {@code @JsonFormat} of Jackson, and without it.
 */
class MicroProfileJsonbFormatSpec extends CompilingSpec {

    private static final String API = '''
        package test;

        import java.math.BigDecimal;
        import java.time.LocalDate;
        import java.time.LocalDateTime;
        import java.time.OffsetTime;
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
            @JsonbDateFormat(value = "HH:mm 'offset' Z", locale = "en-ZA")
            private OffsetTime standup;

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
            public OffsetTime getStandup() { return standup; }
            public void setStandup(OffsetTime standup) { this.standup = standup; }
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
                hero.setStandup(OffsetTime.parse("11:05+02:00"));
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
        argument(registry, "id", "id").description.content == "ID-00000000 en-US"
        AstPrinter.printAst(argument(registry, "id", "id").type) == "String"
        argument(registry, "coordinates", "coordinates").description.content == "00.0000000 longlat en-GB"
        AstPrinter.printAst(argument(registry, "coordinates", "coordinates").type) == "[String]"

        and: "the format of MicroProfile GraphQL takes precedence"
        argument(registry, "checkin", "date").description.content == "MM/dd/yyyy"
        argument(registry, "track", "track").description.content == "00.0000000 longlat en-GB"

        and: "on the properties of a model class, for both types"
        ["Hero", "HeroInput"].every { name ->
            description(registry, name, "checkin") == "The last check-in (MM/dd/yyyy)" && type(registry, name, "checkin") == "String"
                    && description(registry, name, "idNumber") == "ID-00000000 en-US" && type(registry, name, "idNumber") == "String"
                    && description(registry, name, "fans") == "en-US" && type(registry, name, "fans") == "String"
                    && description(registry, name, "founded") == "dd.MM.yyyy" && type(registry, name, "founded") == "String"
                    && description(registry, name, "unformatted") == "ISO-8601" && type(registry, name, "unformatted") == "Date"
                    && description(registry, name, "standup") == "HH:mm 'offset' Z en-ZA" && type(registry, name, "standup") == "String"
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
        query('{ hero { checkin idNumber fans founded unformatted standup } }', api) ==
            [hero: [checkin: "09/09/2019", idNumber: "ID-12345678", fans: "123,456,789", founded: "01.03.1963", unformatted: "2000-01-01",
                    standup: "11:05 offset +0200"]]
        query('''mutation { update(hero: {checkin: "12/31/1999", idNumber: "ID-00000007", fans: "1,000", founded: "02.03.2004",
            standup: "09:30 offset +0100"}) { checkin idNumber fans founded standup } }''', api) ==
            [update: [checkin: "12/31/1999", idNumber: "ID-00000007", fans: "1,000", founded: "02.03.2004", standup: "09:30 offset +0100"]]
    }

    void "a format of JSON-B or Jackson on a value that GraphQL does not format is left to Micronaut Serialization, with a warning"() {
        given:
        List<String> warnings = []

        when:
        Path api = compile("test.Api", '''
            package test;

            import com.fasterxml.jackson.annotation.JsonFormat;
            import jakarta.json.bind.annotation.JsonbNumberFormat;
            import java.time.Instant;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Patrol {
                @JsonFormat(pattern = "yyyy-MM-dd HH:mm", timezone = "UTC")
                private Instant start;
                public Instant getStart() { return start; }
                public void setStart(Instant start) { this.start = start; }
            }

            @GraphQLApi
            public class Api {
                @Query
                @JsonbNumberFormat("#")
                public String name() {
                    return "name";
                }

                @Query
                public Patrol patrol() {
                    Patrol patrol = new Patrol();
                    patrol.setStart(Instant.parse("2020-01-12T10:00:00Z"));
                    return patrol;
                }
            }
            ''', warnings)
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then: "the values keep their GraphQL types"
        description(registry, "Query", "name") == null
        type(registry, "Query", "name") == "String"
        description(registry, "Patrol", "start") == null
        type(registry, "Patrol", "start") == "DateTime"
        and: "the DateTime scalar serializes the Instant, not the pattern"
        query('{ name patrol { start } }', api) == [name: "name", patrol: [start: "2020-01-12T10:00:00Z"]]

        and: "the compiler warns of the formats that are not applied"
        warnings.findAll { it.contains("is not applied in GraphQL") }.size() == 2
        warnings.any { it.contains("The format of JSON-B or Jackson of a java.lang.String is not applied in GraphQL") }
        warnings.any { it.contains("The format of JSON-B or Jackson of a java.time.Instant is not applied in GraphQL") }
    }

    void "a class that is not a model of GraphQL, with a format of JSON-B or Jackson on a value that GraphQL does not format, compiles without a warning"() {
        given:
        List<String> warnings = []

        when:
        Path classes = compile("test.Dto", '''
            package test;

            import com.fasterxml.jackson.annotation.JsonFormat;
            import jakarta.json.bind.annotation.JsonbDateFormat;
            import java.time.Instant;
            import java.time.YearMonth;

            @io.micronaut.serde.annotation.Serdeable
            public class Dto {
                @JsonFormat(pattern = "yyyy-MM-dd'T'HH:mm:ssX", timezone = "UTC")
                private Instant at;
                @JsonbDateFormat("yyyy-MM")
                private YearMonth month;
                public Instant getAt() { return at; }
                public void setAt(Instant at) { this.at = at; }
                public YearMonth getMonth() { return month; }
                public void setMonth(YearMonth month) { this.month = month; }
            }
            ''', warnings)

        then:
        Files.exists(classes.resolve("test/Dto.class"))
        !warnings.any { it.contains("GraphQL") }
    }

    void "without Micronaut Serialization, the formats of JSON-B and @JsonbTransient are read themselves"() {
        when: "the annotations of JSON-B are not replaced by the processor of Micronaut Serialization"
        Path api = compileWithout("test.Api", API.replace('private LocalDate unformatted;', 'private LocalDate unformatted;\n            @JsonbTransient private String secret;\n'
                        + '            public String getSecret() { return secret; }\n            public void setSecret(String secret) { this.secret = secret; }')
                .replace('import jakarta.json.bind.annotation.JsonbNumberFormat;', 'import jakarta.json.bind.annotation.JsonbNumberFormat;\n        import jakarta.json.bind.annotation.JsonbTransient;')) { String entry ->
            new File(entry).name.startsWith("micronaut-serde-processor")
        }
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then: "a number format without a locale is described without one, where Micronaut Serialization gives it en-US"
        description(registry, "Query", "battle") == "The last battle (HH:mm:ss dd-MM-yyyy en-GB)"
        argument(registry, "id", "id").description.content == "ID-00000000"
        argument(registry, "coordinates", "coordinates").description.content == "00.0000000 longlat en-GB"
        argument(registry, "checkin", "date").description.content == "MM/dd/yyyy"
        ["Hero", "HeroInput"].every { name ->
            description(registry, name, "checkin") == "The last check-in (MM/dd/yyyy)" && type(registry, name, "idNumber") == "String"
                    && description(registry, name, "fans") == "en-US" && description(registry, name, "founded") == "dd.MM.yyyy"
                    && type(registry, name, "unformatted") == "Date" && field(registry, name, "secret") == null
        }

        and:
        query('{ battle id(id: "ID-00000042") hero { checkin idNumber fans unformatted } }', api) ==
            [battle: "10:00:00 12-01-2020", id: "42", hero: [checkin: "09/09/2019", idNumber: "ID-12345678", fans: "123,456,789", unformatted: "2000-01-01"]]
    }

    void "the @JsonFormat and @JsonIgnore of Jackson, which Micronaut Serialization maps, format and leave out a property"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import com.fasterxml.jackson.annotation.JsonFormat;
            import com.fasterxml.jackson.annotation.JsonIgnore;
            import java.math.BigDecimal;
            import java.time.LocalDate;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Hero {
                @JsonFormat(pattern = "dd MMMM yyyy", locale = "en-GB")
                private LocalDate born;
                @JsonFormat(pattern = "#,##0.00", locale = "de-DE")
                private BigDecimal balance;
                @JsonIgnore
                private String secret;
                @JsonFormat(shape = JsonFormat.Shape.STRING)
                private LocalDate plain;

                public LocalDate getBorn() { return born; }
                public void setBorn(LocalDate born) { this.born = born; }
                public BigDecimal getBalance() { return balance; }
                public void setBalance(BigDecimal balance) { this.balance = balance; }
                public String getSecret() { return secret; }
                public void setSecret(String secret) { this.secret = secret; }
                public LocalDate getPlain() { return plain; }
                public void setPlain(LocalDate plain) { this.plain = plain; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public Hero hero() {
                    Hero hero = new Hero();
                    hero.setBorn(LocalDate.parse("1963-03-01"));
                    hero.setBalance(new BigDecimal("1234567.5"));
                    hero.setSecret("secret");
                    hero.setPlain(LocalDate.parse("2000-01-01"));
                    return hero;
                }

                @Mutation
                public Hero update(Hero hero) {
                    return hero;
                }
            }
            ''')
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        ["Hero", "HeroInput"].every { name ->
            description(registry, name, "born") == "dd MMMM yyyy en-GB" && type(registry, name, "born") == "String"
                    && description(registry, name, "balance") == "#,##0.00 de-DE" && type(registry, name, "balance") == "String"
                    && field(registry, name, "secret") == null
                    && description(registry, name, "plain") == "ISO-8601" && type(registry, name, "plain") == "Date"
        }

        and:
        query('{ hero { born balance plain } }', api) == [hero: [born: "01 March 1963", balance: "1.234.567,50", plain: "2000-01-01"]]
        query('mutation { update(hero: {born: "24 December 2023", balance: "7,25"}) { born balance } }', api) ==
            [update: [born: "24 December 2023", balance: "7,25"]]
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
