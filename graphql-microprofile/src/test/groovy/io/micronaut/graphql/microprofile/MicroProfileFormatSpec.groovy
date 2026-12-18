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
import graphql.language.AstPrinter
import graphql.language.FieldDefinition
import graphql.language.InputObjectTypeDefinition
import graphql.language.InputValueDefinition
import graphql.language.Node
import graphql.language.ObjectTypeDefinition
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest

import java.nio.file.Path

/**
 * {@code @DateFormat} and {@code @NumberFormat} of MicroProfile GraphQL, wherever they are.
 */
class MicroProfileFormatSpec extends CompilingSpec {

    private static final String API = '''
        package test;

        import java.math.BigDecimal;
        import java.time.LocalDate;
        import java.time.LocalTime;
        import java.util.List;
        import java.util.concurrent.CompletableFuture;
        import java.util.concurrent.CompletionStage;
        import org.eclipse.microprofile.graphql.*;

        @io.micronaut.core.annotation.Introspected
        class Hero {
            @DateFormat("MM/dd/yyyy")
            @Description("The birthday")
            private LocalDate birthday;
            private LocalTime patrol;
            private BigDecimal balance;
            private List<@DateFormat("dd.MM.yyyy") LocalDate> holidays;
            private int age;

            public LocalDate getBirthday() { return birthday; }
            public void setBirthday(LocalDate birthday) { this.birthday = birthday; }
            public @DateFormat("hh:mm a") LocalTime getPatrol() { return patrol; }
            public void setPatrol(LocalTime patrol) { this.patrol = patrol; }
            public BigDecimal getBalance() { return balance; }
            public void setBalance(@NumberFormat(value = "#,##0.00", locale = "de-DE") BigDecimal balance) { this.balance = balance; }
            public List<LocalDate> getHolidays() { return holidays; }
            public void setHolidays(List<LocalDate> holidays) { this.holidays = holidays; }
            @NumberFormat("0 years")
            public int getAge() { return age; }
            public void setAge(int age) { this.age = age; }
        }

        @io.micronaut.core.annotation.Introspected
        record Mission(@DateFormat("yyyy/MM/dd") LocalDate day, String name) {
        }

        @GraphQLApi
        public class Api {
            @Query
            @Description("Testing transformed date as a response")
            @DateFormat(value = "dd MMM yyyy", locale = "en-GB")
            public LocalDate transformedDate() {
                return LocalDate.parse("2016-08-16");
            }

            @Query
            @NumberFormat(value = "number #", locale = "en-GB")
            public Integer transformedNumber(Integer input) {
                return input;
            }

            @Query
            public String day(@DateFormat("dd/MM/yyyy") LocalDate date) {
                return date.toString();
            }

            @Query
            public List<String> days(List<@DateFormat("dd/MM/yyyy") LocalDate> dates) {
                return dates.stream().map(LocalDate::toString).toList();
            }

            @Query
            @DateFormat("yyyy")
            public CompletionStage<List<LocalDate>> years() {
                return CompletableFuture.completedFuture(List.of(LocalDate.parse("2001-01-01"), LocalDate.parse("2002-02-02")));
            }

            @Query
            public Hero hero() {
                Hero hero = new Hero();
                hero.setBirthday(LocalDate.parse("1963-03-01"));
                hero.setPatrol(LocalTime.parse("21:30"));
                hero.setBalance(new BigDecimal("1234.5"));
                hero.setHolidays(List.of(LocalDate.parse("2024-12-25")));
                hero.setAge(61);
                return hero;
            }

            @Mutation
            public Hero update(Hero hero) {
                return hero;
            }

            @Query
            public Mission mission() {
                return new Mission(LocalDate.parse("2020-05-04"), "Moon");
            }

            @Mutation
            public String plan(Mission mission) {
                return mission.day() + " " + mission.name();
            }
        }
        '''

    void "a formatted value is a string in the schema, described by its format"() {
        when:
        Path api = compile("test.Api", API)
        String schema = schema(api)

        then: "the description is followed by the format, with its locale"
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema)
        description(registry, "Query", "transformedDate") == "Testing transformed date as a response (dd MMM yyyy en-GB)"
        type(registry, "Query", "transformedDate") == "String"
        description(registry, "Query", "transformedNumber") == "number # en-GB"
        type(registry, "Query", "transformedNumber") == "String"

        and: "arguments, and the elements of lists"
        argument(registry, "day", "date").description.content == "dd/MM/yyyy"
        AstPrinter.printAst(argument(registry, "day", "date").type) == "String"
        argument(registry, "days", "dates").description.content == "dd/MM/yyyy"
        AstPrinter.printAst(argument(registry, "days", "dates").type) == "[String]"
        description(registry, "Query", "years") == "yyyy"
        type(registry, "Query", "years") == "[String]"

        and: "on a field, a getter, a setter's parameter, a type use and a record component, for both types"
        ["Hero", "HeroInput"].every { name ->
            description(registry, name, "birthday") == "The birthday (MM/dd/yyyy)" && type(registry, name, "birthday") == "String"
                    && description(registry, name, "patrol") == "hh:mm a" && type(registry, name, "patrol") == "String"
                    && description(registry, name, "balance") == "#,##0.00 de-DE" && type(registry, name, "balance") == "String"
                    && description(registry, name, "holidays") == "dd.MM.yyyy" && type(registry, name, "holidays") == "[String]"
                    && description(registry, name, "age") == "0 years" && type(registry, name, "age") == "String!"
        }
        ["Mission", "MissionInput"].every { name ->
            description(registry, name, "day") == "yyyy/MM/dd" && type(registry, name, "day") == "String"
                    && description(registry, name, "name") == null
        }
    }

    void "a formatted value is formatted with its pattern and locale, and parsed from it"() {
        given:
        Path api = compile("test.Api", API)

        expect:
        query('{ transformedDate transformedNumber(input: 123) }', api) == [transformedDate: "16 Aug 2016", transformedNumber: "number 123"]
        query('{ day(date: "04/05/2020") days(dates: ["01/02/2003", "04/05/2006"]) years }', api) ==
            [day: "2020-05-04", days: ["2003-02-01", "2006-05-04"], years: ["2001", "2002"]]
        query('{ hero { birthday patrol balance holidays age } }', api) ==
            [hero: [birthday: "03/01/1963", patrol: "09:30 PM", balance: "1.234,50", holidays: ["25.12.2024"], age: "61 years"]]
        query('''mutation { update(hero: {birthday: "12/31/1999", patrol: "07:15 AM", balance: "9.876,54", holidays: ["01.01.2000"], age: "30 years"}) {
            birthday patrol balance holidays age } }''', api) ==
            [update: [birthday: "12/31/1999", patrol: "07:15 AM", balance: "9.876,54", holidays: ["01.01.2000"], age: "30 years"]]
        query('{ mission { day name } }', api) == [mission: [day: "2020/05/04", name: "Moon"]]
        query('mutation { plan(mission: {day: "2021/06/07", name: "Mars"}) }', api) == [plan: "2021-06-07 Mars"]
    }

    void "the values of a source resolver that loads a batch are formatted one by one"() {
        given:
        Path api = compile("test.Api", '''
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            record Agent(String name, int number) {
            }

            @GraphQLApi
            public class Api {
                @Query
                public List<Agent> agents() {
                    return List.of(new Agent("Bond", 7), new Agent("Trevelyan", 12));
                }

                @NumberFormat("000")
                public List<Integer> code(@Source List<Agent> agents) {
                    return agents.stream().map(Agent::number).toList();
                }
            }
            ''')

        when: "the request is executed as the application executes it, with its data loaders"
        ApplicationContext context = start([:], api)
        ExecutionResult result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder('{ agents { name code } }').build()).toCompletableFuture().get()

        then:
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))
        description(registry, "Agent", "code") == "000"
        type(registry, "Agent", "code") == "String"
        result.errors.empty
        result.data == [agents: [[name: "Bond", code: "007"], [name: "Trevelyan", code: "012"]]]

        cleanup:
        context?.close()
    }

    void "a value that does not match its format is an error"() {
        given:
        Path api = compile("test.Api", API)

        when:
        def result = execute('{ day(date: "2020-05-04") }', api)

        then:
        result.errors.size() == 1
        result.data == [day: null]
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
