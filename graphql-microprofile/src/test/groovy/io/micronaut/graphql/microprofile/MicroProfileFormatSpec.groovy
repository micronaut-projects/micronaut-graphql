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

    void "a property whose getter and setter have formats of their own is given in one, and parsed, as is its default value, with the other"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import java.time.LocalDate;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Trip {
                private LocalDate start;
                private LocalDate end;
                private Integer price;
                private LocalDate booked;

                @Description("The first day")
                @DateFormat(value = "dd MMM yyyy", locale = "en-GB")
                public LocalDate getStart() { return start; }

                @DateFormat("yyyy/MM/dd")
                public void setStart(LocalDate start) { this.start = start; }

                @DateFormat(value = "dd MMM yyyy", locale = "en-GB")
                public LocalDate getEnd() { return end; }

                @DefaultValue("31. Dezember 2020")
                public void setEnd(@DateFormat(value = "d. MMMM yyyy", locale = "de-DE") LocalDate end) { this.end = end; }

                @NumberFormat(value = "0 GBP", locale = "en-GB")
                public Integer getPrice() { return price; }

                @NumberFormat(value = "0 pounds", locale = "en-GB")
                public void setPrice(@NonNull Integer price) { this.price = price; }

                @DateFormat("yyyy/MM/dd")
                public LocalDate getBooked() { return booked; }

                @jakarta.json.bind.annotation.JsonbDateFormat("dd-MM-yyyy")
                public void setBooked(LocalDate booked) { this.booked = booked; }
            }

            @GraphQLApi
            class Api {
                @Query
                public Trip plan(Trip trip) { return trip; }

                @Query
                public Trip planned(@DefaultValue("{\\"start\\": \\"2021/01/02\\", \\"end\\": \\"3. Januar 2021\\", \\"price\\": \\"5 pounds\\", \\"booked\\": \\"31-12-2020\\"}") Trip trip) { return trip; }
            }
            ''')
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        type(registry, "Trip", "price") == "String"
        type(registry, "TripInput", "price") == "String!"
        type(registry, "TripInput", "end") == "String"
        description(registry, "Trip", "start") == "The first day (dd MMM yyyy en-GB)"
        description(registry, "TripInput", "start") == "The first day (yyyy/MM/dd)"
        description(registry, "Trip", "end") == "dd MMM yyyy en-GB"
        description(registry, "TripInput", "end") == "d. MMMM yyyy de-DE"

        expect:
        query('{ plan(trip: {start: "2020/08/16", end: "17. August 2020", price: "3 pounds"}) { start end price } }', api) ==
            [plan: [start: "16 Aug 2020", end: "17 Aug 2020", price: "3 GBP"]]
        query('{ plan(trip: {start: "2020/08/16", price: "3 pounds"}) { end } }', api) == [plan: [end: "31 Dec 2020"]]
        query('{ planned { start end price booked } }', api) ==
            [planned: [start: "02 Jan 2021", end: "03 Jan 2021", price: "5 GBP", booked: "2020/12/31"]]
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

    void "the format of the type or the elements of the result of a method with parameters is applied, as that of one without is"() {
        given:
        Path api = compile("test.Api", '''
            package test;

            import java.time.LocalDate;
            import java.util.List;
            import java.util.Optional;
            import java.util.concurrent.CompletableFuture;
            import java.util.concurrent.CompletionStage;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Agent {
                private int number;
                private List<LocalDate> leave;

                public int getNumber() { return number; }
                public void setNumber(int number) { this.number = number; }
                public List<LocalDate> getLeave() { return leave; }
                public Agent setLeave(List<@DateFormat("yyyy/MM/dd") LocalDate> leave) { this.leave = leave; return this; }
            }

            @GraphQLApi
            public class Api {
                private static LocalDate day(int year) {
                    return LocalDate.of(year, 1, 2);
                }

                @Query
                public List<@DateFormat("dd/MM/yyyy") LocalDate> without() {
                    return List.of(day(2020));
                }

                @Query
                public List<@DateFormat("dd/MM/yyyy") LocalDate> list(@Name("year") int year) {
                    return List.of(day(year));
                }

                @Query
                public @DateFormat("dd/MM/yyyy") LocalDate one(@Name("year") int year) {
                    return day(year);
                }

                @Query
                public Optional<@DateFormat("dd/MM/yyyy") LocalDate> optional(@Name("year") int year) {
                    return Optional.of(day(year));
                }

                @Query
                public CompletionStage<List<@DateFormat("dd/MM/yyyy") LocalDate>> later(@Name("year") int year) {
                    return CompletableFuture.completedFuture(List.of(day(year)));
                }

                @Query
                public String argument(@Name("days") List<@DateFormat("dd/MM/yyyy") LocalDate> days) {
                    return days.toString();
                }

                @Query
                public Agent agent(@Name("number") int number) {
                    Agent agent = new Agent().setLeave(List.of(day(2021)));
                    agent.setNumber(number);
                    return agent;
                }

                public List<@NumberFormat("000") Integer> codes(@Source Agent agent) {
                    return List.of(agent.getNumber(), 8);
                }
            }
            ''')

        when:
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        ["without", "list", "later"].every { type(registry, "Query", it) == "[String]" && description(registry, "Query", it) == "dd/MM/yyyy" }
        ["one", "optional"].every { type(registry, "Query", it) == "String" && description(registry, "Query", it) == "dd/MM/yyyy" }
        type(registry, "Agent", "codes") == "[String]"
        description(registry, "Agent", "codes") == "000"

        and: "the format of a parameter is not that of the method, nor that of a setter's parameter one of what the setter returns"
        type(registry, "Query", "argument") == "String"
        description(registry, "Query", "argument") == null
        type(registry, "Agent", "leave") == "[String]"
        description(registry, "Agent", "leave") == "yyyy/MM/dd"

        and:
        query('''{ without list(year: 2020) one(year: 2020) optional(year: 2020) later(year: 2020) argument(days: ["02/01/2020"])
                agent(number: 7) { codes leave } }''', api) ==
            [without: ["02/01/2020"], list: ["02/01/2020"], one: "02/01/2020", optional: "02/01/2020", later: ["02/01/2020"],
             argument: "[2020-01-02]", agent: [codes: ["007", "008"], leave: ["2021/01/02"]]]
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

    void "a formatted number that its Java type cannot hold is an error"() {
        given:
        Path api = compile("test.Api", '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String small(@NumberFormat("0") byte v) {
                    return "" + v;
                }

                @Query
                public String large(@NumberFormat("0") long v) {
                    return "" + v;
                }

                @Query
                public String whole(@NumberFormat(value = "0.0", locale = "en") Integer v) {
                    return "" + v;
                }
            }
            ''')

        when:
        def result = execute('{ small(v: "300") large(v: "99999999999999999999") whole(v: "1.5") }', api)

        then:
        result.errors*.exception*.message as Set == [
            "Invalid value for v: 300 is not a value of the type byte",
            "Invalid value for v: 99999999999999999999 is not a value of the type long",
            "Invalid value for v: 1.5 is not a value of the type Integer"] as Set
        result.data == [small: null, large: null, whole: null]

        and:
        query('{ small(v: "-128") large(v: "9223372036854775807") whole(v: "3.0") }', api) ==
            [small: "-128", large: "9223372036854775807", whole: "3"]
    }

    void "a date or a time without a format is described by the format of its scalar, ISO-8601, after its description"() {
        given:
        Path api = compile("test.Api", '''
            package test;

            import java.time.*;
            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Hero {
                private LocalDate birthday;
                @Description("The patrol")
                private LocalTime patrol;
                private LocalDateTime lastBattle;
                private OffsetDateTime lastSeen;
                private ZonedDateTime nextMission;
                private Instant created;
                private List<LocalDate> holidays;
                private String name;

                public LocalDate getBirthday() { return birthday; }
                public void setBirthday(LocalDate birthday) { this.birthday = birthday; }
                public LocalTime getPatrol() { return patrol; }
                public void setPatrol(LocalTime patrol) { this.patrol = patrol; }
                @Description("The last battle")
                public LocalDateTime getLastBattle() { return lastBattle; }
                public void setLastBattle(LocalDateTime lastBattle) { this.lastBattle = lastBattle; }
                public OffsetDateTime getLastSeen() { return lastSeen; }
                public void setLastSeen(OffsetDateTime lastSeen) { this.lastSeen = lastSeen; }
                public ZonedDateTime getNextMission() { return nextMission; }
                public void setNextMission(ZonedDateTime nextMission) { this.nextMission = nextMission; }
                public Instant getCreated() { return created; }
                public void setCreated(Instant created) { this.created = created; }
                public List<LocalDate> getHolidays() { return holidays; }
                public void setHolidays(List<LocalDate> holidays) { this.holidays = holidays; }
                public String getName() { return name; }
                public void setName(String name) { this.name = name; }
            }

            @io.micronaut.core.annotation.Introspected
            record Mission(LocalDate day, @Description("The name") String name) {
            }

            @GraphQLApi
            public class Api {
                @Query
                @Description("The day")
                public LocalDate today() {
                    return LocalDate.parse("2016-08-16");
                }

                @Query
                public String day(LocalDate date) {
                    return date.toString();
                }

                @Query
                public Hero hero() {
                    Hero hero = new Hero();
                    hero.setBirthday(LocalDate.parse("1963-03-01"));
                    hero.setPatrol(LocalTime.parse("21:30:15"));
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
            }
            ''')

        when:
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then: "the value keeps its scalar"
        description(registry, "Query", "today") == "The day (ISO-8601)"
        type(registry, "Query", "today") == "Date"
        argument(registry, "day", "date").description.content == "ISO-8601"
        AstPrinter.printAst(argument(registry, "day", "date").type) == "Date"

        and: "on a field, a getter and a record component, for both types"
        ["Hero", "HeroInput"].every { name ->
            description(registry, name, "birthday") == "ISO-8601" && type(registry, name, "birthday") == "Date"
                    && description(registry, name, "patrol") == "The patrol (ISO-8601)" && type(registry, name, "patrol") == "Time"
                    && description(registry, name, "lastBattle") == "The last battle (ISO-8601)"
                    && type(registry, name, "lastBattle") == "LocalDateTime"
                    && description(registry, name, "lastSeen") == "ISO-8601" && type(registry, name, "lastSeen") == "DateTime"
                    && description(registry, name, "nextMission") == "ISO-8601"
                    && description(registry, name, "created") == "ISO-8601"
                    && description(registry, name, "holidays") == "ISO-8601" && type(registry, name, "holidays") == "[Date]"
                    && description(registry, name, "name") == null
        }
        description(registry, "Mission", "day") == "ISO-8601"
        description(registry, "Mission", "name") == "The name"

        and: "the value is formatted by its scalar"
        query('{ today day(date: "2020-05-04") hero { birthday patrol } }', api) ==
            [today: "2016-08-16", day: "2020-05-04", hero: [birthday: "1963-03-01", patrol: "21:30:15"]]
    }

    void "a date with a scalar of its own is not described by ISO-8601"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                @io.micronaut.graphql.annotation.GraphQLScalar("Date")
                public java.time.LocalDate day() { return java.time.LocalDate.of(2020, 5, 4); }
            }
            ''')
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        type(registry, "Query", "day") == "Date"
        description(registry, "Query", "day") == null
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
