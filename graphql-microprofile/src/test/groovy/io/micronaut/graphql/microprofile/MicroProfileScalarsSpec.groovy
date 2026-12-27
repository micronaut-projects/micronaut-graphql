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

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.Scalars
import graphql.language.AstPrinter
import graphql.language.FieldDefinition
import graphql.language.InputObjectTypeDefinition
import graphql.language.ObjectTypeDefinition
import graphql.language.StringValue
import graphql.schema.Coercing
import graphql.schema.CoercingSerializeException
import graphql.schema.GraphQLScalarType
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLJsonSerializer
import io.micronaut.graphql.binding.GraphQLScalarProvider
import io.micronaut.graphql.binding.GraphQLSchemaConfiguration

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime

class MicroProfileScalarsSpec extends CompilingSpec {

    static final String OPTION = "-Amicronaut.graphql.microprofile.scalars=microprofile"

    static final String API = '''
            package test;

            import java.time.LocalDateTime;
            import java.time.OffsetDateTime;
            import java.util.List;
            import java.util.OptionalLong;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Event {
                @Id
                private long id;
                private long count;
                private Long total;
                private LocalDateTime at;
                private List<Long> counts;
                private List<LocalDateTime> times;

                public long getId() { return id; }
                public void setId(long id) { this.id = id; }
                public long getCount() { return count; }
                public void setCount(long count) { this.count = count; }
                public Long getTotal() { return total; }
                public void setTotal(Long total) { this.total = total; }
                public LocalDateTime getAt() { return at; }
                public void setAt(LocalDateTime at) { this.at = at; }
                public List<Long> getCounts() { return counts; }
                public void setCounts(List<Long> counts) { this.counts = counts; }
                public List<LocalDateTime> getTimes() { return times; }
                public void setTimes(List<LocalDateTime> times) { this.times = times; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public long count(long count) { return count; }

                @Query
                public Long total(Long total) { return total; }

                @Query
                public OptionalLong maybe() { return OptionalLong.of(7); }

                @Query
                public LocalDateTime at(LocalDateTime at) { return at; }

                @Query
                public OffsetDateTime offset(OffsetDateTime offset) { return offset; }

                @Query
                public List<Long> counts(List<Long> counts) { return counts; }

                @Query
                public Event event(Event event) { return event; }
            }
            '''

    void "with the option, long, Long and LocalDateTime map to BigInteger and DateTime, in lists and inputs too, and values round-trip"() {
        when:
        Path api = compileWithOptions("test.Api", API, [OPTION])
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        field(registry, "Query", "count") == 'count(count: BigInteger!): BigInteger!'
        field(registry, "Query", "total") == 'total(total: BigInteger): BigInteger'
        field(registry, "Query", "maybe") == 'maybe: BigInteger'
        field(registry, "Query", "at") == 'at(at: DateTime): DateTime'
        field(registry, "Query", "offset") == 'offset(offset: DateTime): DateTime'
        field(registry, "Query", "counts") == 'counts(counts: [BigInteger]): [BigInteger]'
        field(registry, "Event", "id") == 'id: ID!'
        field(registry, "Event", "count") == 'count: BigInteger!'
        field(registry, "Event", "total") == 'total: BigInteger'
        field(registry, "Event", "at") == 'at: DateTime'
        field(registry, "Event", "counts") == 'counts: [BigInteger]'
        field(registry, "Event", "times") == 'times: [DateTime]'
        inputField(registry, "EventInput", "id") == 'id: ID!'
        inputField(registry, "EventInput", "count") == 'count: BigInteger!'
        inputField(registry, "EventInput", "at") == 'at: DateTime'
        inputField(registry, "EventInput", "times") == 'times: [DateTime]'
        !registry.scalars().containsKey("Long")
        !registry.scalars().containsKey("LocalDateTime")
        Files.exists(api.resolve(MicroProfileScalarProvider.RESOURCE))

        expect:
        query('{ count(count: 9007199254740993) total(total: -5) maybe counts(counts: [1, 2]) }', api) ==
                [count: 9007199254740993G, total: -5G, maybe: 7G, counts: [1G, 2G]]
        query('{ at(at: "2020-01-12T10:00:00") offset(offset: "2020-01-12T10:00:00Z") }', api) ==
                [at: "2020-01-12T10:00:00", offset: "2020-01-12T10:00:00Z"]
        query('{ event(event: {id: "3", count: 4, total: 5, at: "2019-10-23T11:46:34.263", counts: [6], times: ["2019-10-23T11:46:34"]}) { id count total at counts times } }', api) ==
                [event: [id: "3", count: 4G, total: 5G, at: "2019-10-23T11:46:34.263", counts: [6G], times: ["2019-10-23T11:46:34"]]]

        and: "a value beyond 64 bits is not cut to its low bits"
        ExecutionResult tooLarge = execute('{ count(count: 18446744073709551617) }', api)
        tooLarge.errors.size() == 1
        tooLarge.errors[0].message.endsWith('Invalid value for count: expected a 64-bit integer')

        and: "a value that is not an ISO-8601 date and time does not validate"
        ExecutionResult invalid = execute('{ at(at: "Today") }', api)
        invalid.errors*.message == ["Validation error (WrongType@[at]) : argument 'at' with value 'StringValue{value='Today'}' is not a valid 'DateTime' - Expected an ISO-8601 DateTime but was Today"]
    }

    void "a file of a multipart request maps to Upload #title"() {
        when:
        Path api = compileWithOptions("test.Api", '''
            package test;

            import io.micronaut.http.multipart.CompletedFileUpload;
            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Album {
                private String title;
                private List<CompletedFileUpload> photos;

                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
                public List<CompletedFileUpload> getPhotos() { return photos; }
                public void setPhotos(List<CompletedFileUpload> photos) { this.photos = photos; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public String ping() { return "pong"; }

                @Mutation
                public String attach(@NonNull CompletedFileUpload file) { return file.getFilename(); }

                @Mutation
                public String attachAll(List<CompletedFileUpload> files) { return files.get(1).getFilename(); }

                @Mutation
                public String attachAlbum(Album album) { return album.getTitle() + " " + album.getPhotos().get(0).getFilename(); }
            }
            ''', options)
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        registry.scalars().containsKey("Upload")
        field(registry, "Mutation", "attach") == 'attach(file: Upload!): String'
        field(registry, "Mutation", "attachAll") == 'attachAll(files: [Upload]): String'
        inputField(registry, "AlbumInput", "photos") == 'photos: [Upload]'

        where:
        title                                      | options
        "with the scalars of MicroProfile GraphQL" | [OPTION]
        "with the scalars of Micronaut GraphQL"    | []
    }

    void "a list converts to a sorted set, a deque and an array of lists, of the scalars and the formats of MicroProfile GraphQL"() {
        when:
        Path api = compileWithOptions("test.Api", '''
            package test;

            import java.time.LocalDate;
            import java.util.Deque;
            import java.util.List;
            import java.util.SortedSet;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String ids(SortedSet<Long> ids) { return ids.first() + 1L + " " + ids; }

                @Query
                public String days(SortedSet<@DateFormat("dd/MM/yyyy") LocalDate> days) { return days.toString(); }

                @Query
                public String latest(@NumberFormat("0 EUR") Deque<Integer> amounts) { return amounts.getLast() + 1 + " " + amounts; }

                @Query
                public long sum(List<Long>[] rows) {
                    long sum = 0;
                    for (List<Long> row : rows) {
                        for (long value : row) {
                            sum += value;
                        }
                    }
                    return sum;
                }
            }
            ''', [OPTION])

        then:
        query('''{
            ids(ids: [3, 1])
            days(days: ["03/02/2026", "01/02/2026"])
            latest(amounts: ["1 EUR", "2 EUR"])
            sum(rows: [[1], [2, 3]])
        }''', api) == [ids: "2 [1, 3]", days: "[2026-02-01, 2026-02-03]", latest: "3 [1, 2]", sum: 6G]
    }

    void "without the option, long, Long and LocalDateTime keep the Long and LocalDateTime scalars"() {
        when:
        Path api = compileWithOptions("test.Api", API, option == null ? [] : [option])
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        field(registry, "Query", "count") == 'count(count: Long!): Long!'
        field(registry, "Query", "at") == 'at(at: LocalDateTime): LocalDateTime'
        field(registry, "Query", "offset") == 'offset(offset: DateTime): DateTime'
        field(registry, "Event", "id") == 'id: ID!'
        field(registry, "Event", "counts") == 'counts: [Long]'
        inputField(registry, "EventInput", "times") == 'times: [LocalDateTime]'
        !Files.exists(api.resolve(MicroProfileScalarProvider.RESOURCE))

        expect:
        query('{ count(count: 9007199254740993) at(at: "2020-01-12T10:00:00") }', api) == [count: 9007199254740993L, at: "2020-01-12T10:00:00"]

        and: "the DateTime scalar still takes an offset only"
        execute('{ offset(offset: "2020-01-12T10:00:00") }', api).errors*.message ==
                ["Validation error (WrongType@[offset]) : argument 'offset' with value 'StringValue{value='2020-01-12T10:00:00'}' is not a valid 'DateTime' - Expected an ISO-8601 DateTime but was 2020-01-12T10:00:00"]

        where:
        option << [null, "-Amicronaut.graphql.microprofile.scalars=micronaut"]
    }

    void "the DateTime scalar of the option gives #value of type #value.class.simpleName as #expected"() {
        expect:
        MicroProfileScalarProvider.DATE_TIME.coercing.serialize(value, GraphQLContext.getDefault(), Locale.ROOT) == expected
        ((StringValue) MicroProfileScalarProvider.DATE_TIME.coercing.valueToLiteral(value, GraphQLContext.getDefault(), Locale.ROOT)).value == expected

        where:
        value                                                             | expected
        LocalDateTime.parse("2020-01-12T10:00:30")                        | "2020-01-12T10:00:30"
        OffsetDateTime.parse("2020-01-12T10:00:30+01:00")                 | "2020-01-12T10:00:30+01:00"
        ZonedDateTime.parse("2020-01-12T10:00:30+01:00[Europe/Paris]")    | "2020-01-12T10:00:30+01:00"
        Instant.parse("2020-01-12T10:00:30Z")                             | "2020-01-12T10:00:30Z"
        "2020-01-12T10:00:30"                                             | "2020-01-12T10:00:30"
        "2020-01-12T10:00:30Z"                                            | "2020-01-12T10:00:30Z"
    }

    void "the DateTime scalar of the option does not give #value of type #value.class.simpleName"() {
        when:
        MicroProfileScalarProvider.DATE_TIME.coercing.serialize(value, GraphQLContext.getDefault(), Locale.ROOT)

        then:
        def e = thrown(CoercingSerializeException)
        e.message == message
        e.cause == null

        where:
        value                         | message
        LocalDate.parse("2020-01-12") | "Expected an ISO-8601 DateTime but was LocalDate"
        "Today"                       | "Expected an ISO-8601 DateTime but was a String that is not one"
        "x" * 70                      | "Expected an ISO-8601 DateTime but was a String that is not one"
    }

    void "the error of a DateTime of the option that cannot write the server's #kind has its type, not its value"() {
        given:
        Path api = compileWithOptions("test.Api", '''
            package test;

            import java.util.Objects;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String valid() {
                    return "yes";
                }

                @Query
                public Object at(String kind) {
                    return switch (kind) {
                        case "text" -> "s3cret";
                        case "long text" -> "s3cret".repeat(1000);
                        case "entity" -> new Account("s3cret");
                        case "entity whose toString fails" -> new Account(null);
                        case "value of another Java type" -> java.net.URI.create("s3cret");
                        case "earliest instant" -> java.time.Instant.MIN;
                        case "latest instant" -> java.time.Instant.MAX;
                        default -> new Object() {
                            @Override
                            public String toString() { return "s3cret"; }
                        };
                    };
                }

                record Account(String password) {
                    @Override
                    public String toString() { return "Account " + Objects.requireNonNull(password, "s3cret"); }
                }
            }
            ''', [OPTION, "-Amicronaut.graphql.schema.scalars=java.lang.Object=DateTime"])
        ApplicationContext context = start([:], api)

        when:
        ExecutionResult result = context.getBean(GraphQL).execute("{ valid at(kind: \"$kind\") }")

        then: "only the field fails"
        result.getData() == [valid: "yes", at: null]
        result.errors*.message == ["Can't serialize value (/at) : Expected an ISO-8601 DateTime but was $actual" as String]
        result.errors[0].path == ["at"]
        !context.getBean(GraphQLJsonSerializer).serialize(result.toSpecification()).contains("s3cret")

        cleanup:
        context.close()

        where:
        kind                          | actual
        "text"                        | "a String that is not one"
        "long text"                   | "a String that is not one"
        "entity"                      | "Account"
        "entity whose toString fails" | "Account"
        "value of another Java type"  | "URI"
        "earliest instant"            | "Instant"
        "latest instant"              | "Instant"
        "anonymous class"             | "test.Api\$1"
    }

    void "a variable of the DateTime scalar of the option is a date and time, or its text"() {
        given:
        Path api = compileWithOptions("test.Api", API, [OPTION])
        ApplicationContext context = start([:], api)

        when:
        ExecutionResult result = at(context, value)

        then:
        result.errors*.message == errors
        result.data == data

        cleanup:
        context.close()

        where:
        value                                 | data                       | errors
        "2020-01-12T10:00:30"                 | [at: "2020-01-12T10:00:30"] | []
        LocalDateTime.parse("2020-01-12T10:00") | [at: "2020-01-12T10:00:00"] | []
        "2020-01-12T10:00:00.500"             | [at: "2020-01-12T10:00:00.500"] | []
        5                                     | null                       | ["Variable 'at' has an invalid value: Expected a DateTime string but was Integer 5"]
        "Today"                               | null                       | ["Variable 'at' has an invalid value: Expected an ISO-8601 DateTime but was Today"]
    }

    void "a literal of the DateTime scalar of the option is a string"() {
        given:
        Path api = compileWithOptions("test.Api", API, [OPTION])

        expect:
        execute('{ at(at: 5) }', api).errors*.message.any { it.contains("Expected a DateTime string but was IntValue") }
        execute('{ at(at: "Today") }', api).errors*.message.any { it.contains("Expected an ISO-8601 DateTime but was Today") }
        query('{ at(at: "2020-01-12T10:00:30") }', api) == [at: "2020-01-12T10:00:30"]
    }

    private static ExecutionResult at(ApplicationContext context, Object value) {
        context.getBean(GraphQL).execute(ExecutionInput.newExecutionInput('query($at: DateTime) { at(at: $at) }').variables(at: value).build())
    }

    void "a DateTime of the application, from a provider that is asked for it once, takes precedence over that of the option"() {
        given:
        Path api = compileWithOptions("test.Api", API, [OPTION])
        OwnDateTime provider = new OwnDateTime()

        expect:
        coercing(api).is(MicroProfileScalarProvider.DATE_TIME.coercing)
        coercing(api, provider).is(provider.scalars[0].coercing)
        provider.asked == 2
    }

    private Coercing<?, ?> coercing(Path api, GraphQLScalarProvider... providers) {
        URLClassLoader loader = new URLClassLoader([api.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).singletons(providers).start()
        try {
            return ((GraphQLScalarType) context.getBean(GraphQL).graphQLSchema.getType("DateTime")).coercing
        } finally {
            context.close()
        }
    }

    static class OwnDateTime implements GraphQLScalarProvider {
        int asked

        @Override
        Collection<GraphQLScalarType> getScalars() {
            asked++
            return [GraphQLScalarType.newScalar(Scalars.GraphQLString).name("DateTime").build()]
        }
    }

    void "the option gives no DateTime if the application #title"() {
        given:
        def configuration = new GraphQLSchemaConfiguration()
        configuration.scalars.disabled = disabled as Set
        configuration.scalars.aliases = aliases

        expect:
        new MicroProfileScalarProvider(configuration).scalars*.name == names

        where:
        title                        | disabled     | aliases                       | names
        "leaves it as it is"         | []           | [:]                           | ["DateTime"]
        "turns it off"               | ["DateTime"] | [:]                           | []
        "renames it"                 | []           | [DateTime: "OffsetDateTime"]  | []
        "names another scalar so"    | []           | [LocalDateTime: "DateTime"]   | []
    }

    void "the scalars that micronaut.graphql.schema.scalars maps take precedence over the option"() {
        when:
        Path api = compileWithOptions("test.Api", API, [OPTION, "-Amicronaut.graphql.schema.scalars=java.lang.Long=Long"])
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        field(registry, "Query", "count") == 'count(count: BigInteger!): BigInteger!'
        field(registry, "Query", "total") == 'total(total: Long): Long'
    }

    void "a value of the option that is none of micronaut and microprofile fails the build"() {
        when:
        compileWithOptions("test.Api", API, ["-Amicronaut.graphql.microprofile.scalars=spec"])

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The annotation processor option micronaut.graphql.microprofile.scalars is spec, which is none of micronaut and microprofile")
    }

    void "an OffsetTime is a Time with an offset, as a LocalTime is one without, #description"() {
        when:
        Path api = compileWithOptions("test.Api", '''
            package test;

            import java.time.LocalTime;
            import java.time.OffsetTime;
            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Patrol {
                @Description("The start")
                private OffsetTime start;
                @DefaultValue("18:00+01:00")
                private OffsetTime end;
                private List<OffsetTime> breaks;

                public OffsetTime getStart() { return start; }
                public void setStart(OffsetTime start) { this.start = start; }
                public OffsetTime getEnd() { return end; }
                public void setEnd(OffsetTime end) { this.end = end; }
                public List<OffsetTime> getBreaks() { return breaks; }
                public void setBreaks(List<OffsetTime> breaks) { this.breaks = breaks; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public OffsetTime at(@DefaultValue("09:00Z") OffsetTime at) { return at; }

                @Query
                public LocalTime local(LocalTime local) { return local; }

                @Query
                public Patrol patrol(Patrol patrol) { return patrol; }
            }
            ''', options)
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        field(registry, "Query", "at") == 'at(at: Time): Time'
        field(registry, "Patrol", "start") == 'start: Time'
        field(registry, "Patrol", "breaks") == 'breaks: [Time]'
        inputField(registry, "PatrolInput", "start") == 'start: Time'

        and: "described and given a default value as the other dates and times are"
        ObjectTypeDefinition patrol = registry.getType("Patrol", ObjectTypeDefinition).orElseThrow()
        patrol.fieldDefinitions.find { it.name == "start" }.description.content == "The start (ISO-8601)"
        InputObjectTypeDefinition input = registry.getType("PatrolInput", InputObjectTypeDefinition).orElseThrow()
        AstPrinter.printAst(input.inputValueDefinitions.find { it.name == "end" }.defaultValue) == '"18:00+01:00"'

        expect:
        query('{ at local(local: "10:15:30") }', api) == [at: "09:00:00Z", local: "10:15:30"]
        query('{ at(at: "10:15:30+02:00") patrol(patrol: {start: "08:00Z", breaks: ["12:00Z"]}) { start end breaks } }', api) ==
                [at: "10:15:30+02:00", patrol: [start: "08:00:00Z", end: "18:00:00+01:00", breaks: ["12:00:00Z"]]]

        and: "a value without the offset, or with one that is not kept, is an error of its argument"
        execute('{ at(at: "10:15:30") }', api).errors*.message == ["Exception while fetching data (/at) : Invalid value for at: expected OffsetTime"]
        execute('{ local(local: "10:15:30Z") }', api).errors*.message == ["Exception while fetching data (/local) : Invalid value for local: expected LocalTime"]

        where:
        description                                          | options
        "with the scalars of Micronaut GraphQL"              | []
        "with the scalars of MicroProfile GraphQL"           | [OPTION]
    }

    private static String field(TypeDefinitionRegistry registry, String type, String name) {
        ObjectTypeDefinition object = registry.getType(type, ObjectTypeDefinition).orElseThrow()
        FieldDefinition field = object.fieldDefinitions.find { it.name == name }
        String arguments = field.inputValueDefinitions.isEmpty() ? "" :
                "(" + field.inputValueDefinitions.collect { it.name + ": " + AstPrinter.printAst(it.type) }.join(", ") + ")"
        return field.name + arguments + ": " + AstPrinter.printAst(field.type)
    }

    private static String inputField(TypeDefinitionRegistry registry, String type, String name) {
        InputObjectTypeDefinition input = registry.getType(type, InputObjectTypeDefinition).orElseThrow()
        def field = input.inputValueDefinitions.find { it.name == name }
        return field.name + ": " + AstPrinter.printAst(field.type)
    }
}
