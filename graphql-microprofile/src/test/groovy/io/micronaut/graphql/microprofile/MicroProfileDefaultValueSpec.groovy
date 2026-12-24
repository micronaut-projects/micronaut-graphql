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
import graphql.language.InputValueDefinition
import graphql.language.ObjectTypeDefinition
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry

import java.nio.file.Path

class MicroProfileDefaultValueSpec extends CompilingSpec {

    void "an argument with a default value is nullable, even a primitive or a @NonNull one, and null or no value gives the default"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String token(@DefaultValue("true") boolean mask, @NonNull @DefaultValue("Hero") String name,
                                    @DefaultValue("3") int times) {
                    return (mask ? "***" : "abc") + name + times;
                }

                @Query
                public String plain(@io.micronaut.graphql.annotation.Argument(defaultValue = "\\"Plain\\"")
                                    @org.jspecify.annotations.Nullable String plain) {
                    return String.valueOf(plain);
                }
            }
            ''')

        then:
        schema(api).contains('token(mask: Boolean = true, name: String = "Hero", times: Int = 3): String')

        expect:
        query('{ token(mask: false, name: "Bat", times: 1) }', api) == [token: "abcBat1"]
        query('{ token }', api) == [token: "***Hero3"]
        query('{ token(mask: null, times: null) }', api) == [token: "***Hero3"]
        query('{ token(mask: null, name: null, times: null) }', api) == [token: "***Hero3"]

        and: "an argument with a default value of Micronaut GraphQL is null when it is sent as null, as GraphQL sends it"
        query('{ plain }', api) == [plain: "Plain"]
        query('{ plain(plain: null) }', api) == [plain: "null"]
    }

    void "a JSON number of a list default may be zero, or start with zero before a fraction or an exponent, and a list default may be null"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String numbers(@DefaultValue("[0, 0.5, -0.25, 0e1, 10]") List<Double> numbers) {
                    return numbers.toString();
                }

                @Query
                public String none(@DefaultValue("null") String[] none) {
                    return String.valueOf(none);
                }
            }
            ''')

        then:
        schema(api).contains('numbers(numbers: [Float] = [0, 0.5, -0.25, 0E+1, 10]): String')
        schema(api).contains('none(none: [String] = null): String')

        expect:
        query('{ numbers none }', api) == [numbers: "[0.0, 0.5, -0.25, 0.0, 10.0]", none: "null"]
    }

    void "the default of an OptionalInt, OptionalLong or OptionalDouble argument may be null, which the resolver receives as empty"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import java.util.OptionalDouble;
            import java.util.OptionalInt;
            import java.util.OptionalLong;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String limits(@DefaultValue("null") OptionalInt limit, @DefaultValue(" null ") OptionalLong offset,
                                     @DefaultValue("null") OptionalDouble ratio) {
                    return limit + " " + offset + " " + ratio;
                }
            }
            ''')

        then:
        schema(api).contains('limits(limit: Int = null, offset: Long = null, ratio: Float = null): String')

        expect:
        query('{ limits }', api) == [limits: "OptionalInt.empty OptionalLong.empty OptionalDouble.empty"]
        query('{ limits(limit: 2, offset: 3, ratio: 0.5) }', api) == [limits: "OptionalInt[2] OptionalLong[3] OptionalDouble[0.5]"]
    }

    void "an element of a list of OptionalInt may be null in a JSON array default, which the resolver receives as empty"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import java.util.List;
            import java.util.OptionalInt;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String limits(@DefaultValue("[null, 1]") List<OptionalInt> limits) {
                    return String.valueOf(limits);
                }
            }
            ''')

        then:
        schema(api).contains('limits(limits: [Int] = [null, 1]): String')

        expect:
        query('{ limits }', api) == [limits: "[OptionalInt.empty, OptionalInt[1]]"]
    }

    void "a row of an array of primitive arrays may be null in a JSON array default"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import java.util.Arrays;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String rows(@DefaultValue("[null, [1]]") int[][] rows) {
                    return Arrays.deepToString(rows);
                }
            }
            ''')

        then:
        schema(api).contains('= [null, [1]]): String')

        expect:
        query('{ rows }', api) == [rows: "[null, [1]]"]
    }

    void "a JSON array default of a String array is a list of its strings, which a resolver receives one by one"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String tags(@DefaultValue("[\\"a\\", \\"b\\"]") String[] tags) {
                    return tags.length + ":" + String.join("|", tags);
                }
            }
            ''')

        then:
        schema(api).contains('tags(tags: [String] = ["a", "b"]): String')

        expect:
        query('{ tags }', api) == [tags: "2:a|b"]
    }

    void "the default of a formatted argument is a string, which is parsed with the format of the argument"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public Integer code(@NumberFormat("000") @DefaultValue("007") Integer code) {
                    return code;
                }

                @Query
                public List<Integer> codes(@DefaultValue("[\\"001\\", \\"012\\"]") List<@NumberFormat("000") Integer> codes) {
                    return codes;
                }

                @Query
                public List<Integer> agents(@DefaultValue("[\\"007\\"]") List<@NumberFormat("000") Integer> agents) {
                    return agents;
                }
            }
            ''')

        then:
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))
        AstPrinter.printAst(argument(registry, "code", "code").type) == "String"
        AstPrinter.printAst(argument(registry, "code", "code").defaultValue) == '"007"'
        AstPrinter.printAst(argument(registry, "codes", "codes").type) == "[String]"
        AstPrinter.printAst(argument(registry, "codes", "codes").defaultValue) == '["001", "012"]'
        AstPrinter.printAst(argument(registry, "agents", "agents").type) == "[String]"
        AstPrinter.printAst(argument(registry, "agents", "agents").defaultValue) == '["007"]'

        expect:
        query('{ code codes agents }', api) == [code: 7, codes: [1, 12], agents: [7]]
        query('{ code(code: "012") }', api) == [code: 12]
    }

    void "a JSON object default gives each input field a value of its type, under the name of the field in the input type"() {
        when:
        Path api = compile("test.Api", """
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            enum Kind { FLIGHT, STRENGTH }

            @io.micronaut.core.annotation.Introspected
            record Power(@Name("title") String name, @io.micronaut.graphql.annotation.GraphQLName(input = "strength") int level,
                         boolean active, Kind kind, List<String> tags) {
            }

            @io.micronaut.core.annotation.Introspected
            class Suit {
                private final String colour;
                private Power power;
                private List<Power> spares;
                public Suit(String colour) { this.colour = colour; }
                @Name("shade")
                public String getColour() { return colour; }
                public Power getPower() { return power; }
                @Name("main")
                public void setPower(Power power) { this.power = power; }
                public List<Power> getSpares() { return spares; }
                public void setSpares(List<Power> spares) { this.spares = spares; }
                @Override
                public String toString() { return colour + " " + power + " " + spares; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public String power(@DefaultValue("{\\"title\\": \\"Fly\\", \\"strength\\": 3, \\"active\\": true, \\"kind\\": \\"FLIGHT\\", \\"tags\\": []}") Power power) {
                    return power.toString();
                }

                @Query
                public String suit(@DefaultValue(" { \\"colour\\" : \\"red\\" , \\"main\\" : { \\"title\\" : null , \\"strength\\" : -1.5e1, \\"active\\" : false } , \\"spares\\" : [ { \\"strength\\" : 1, \\"active\\" : true } ] } ") Suit suit) {
                    return suit.toString();
                }
            }
            """)
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        AstPrinter.printAst(argument(registry, "power", "power").defaultValue) ==
                '{title : "Fly", strength : 3, active : true, kind : FLIGHT, tags : []}'
        AstPrinter.printAst(argument(registry, "suit", "suit").defaultValue) ==
                '{colour : "red", main : {title : null, strength : -15, active : false}, spares : [{strength : 1, active : true}]}'

        expect:
        query('{ power }', api) == [power: "Power[name=Fly, level=3, active=true, kind=FLIGHT, tags=[]]"]
    }

    void "a string default may have any character, and so may a string in a JSON default, by its escape"() {
        when:
        Path api = compile("test.Api", """
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public String text(@DefaultValue("\\"a\\" \\\\ \\t\\r\\n\\u0001/é") String text) { return text; }

                @Query
                public Character letter(@DefaultValue("\\"") char letter) { return letter; }

                @Query
                public List<String> texts(@DefaultValue("[\\"\\\\\\"a\\\\\\" \\\\\\\\ \\\\/ \\\\b\\\\f\\\\n\\\\r\\\\t \\\\u00e9\\\\u00E9\\"]") List<String> texts) { return texts; }
            }
            """)

        then:
        query('{ text letter texts }', api) == [text: '"a" \\ \t\r\n\u0001/é', letter: '"', texts: ['"a" \\ / \b\f\n\r\t éé']]
    }

    void "the default of an enum may be quoted, and that of a list of formatted numbers may be numbers"() {
        when:
        Path api = compile("test.Api", """
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            enum Kind { FLIGHT, STRENGTH }

            @GraphQLApi
            public class Api {
                @Query
                public Kind kind(@DefaultValue("\\"STRENGTH\\"") Kind kind) { return kind; }

                @Query
                public Kind plain(@DefaultValue(" FLIGHT ") Kind kind) { return kind; }

                @Query
                public List<Integer> codes(@DefaultValue("[7, 12]") List<@NumberFormat("0") Integer> codes) { return codes; }
            }
            """)
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        AstPrinter.printAst(argument(registry, "kind", "kind").defaultValue) == 'STRENGTH'
        AstPrinter.printAst(argument(registry, "codes", "codes").defaultValue) == '["7", "12"]'

        expect:
        query('{ kind plain codes }', api) == [kind: "STRENGTH", plain: "FLIGHT", codes: [7, 12]]
    }

    void "the JSON default #json of a #type fails the build"() {
        when:
        compile("test.Api", """
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            enum Kind { FLIGHT, STRENGTH }

            @io.micronaut.core.annotation.Introspected
            class Book {
                private String title;
                private Kind kind;
                private List<Integer> pages;
                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
                public Kind getKind() { return kind; }
                public void setKind(Kind kind) { this.kind = kind; }
                public List<Integer> getPages() { return pages; }
                public void setPages(List<Integer> pages) { this.pages = pages; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public String find(@DefaultValue("${json.replace('\\', '\\\\').replace('"', '\\"')}") $type value) { return ""; }
            }
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@DefaultValue of MicroProfile GraphQL has invalid JSON for parameter value: " + message)

        where:
        type            | json                     | message
        "Book"          | '{"title": ["a"]}'       | "expected java.lang.String but found JSON array"
        "Book"          | '{"title": {"a": 1}}'    | "expected java.lang.String but found JSON object"
        "Book"          | '{"kind": {}}'           | "expected test.Kind but found JSON object"
        "Book"          | '{"pages": {}}'          | "expected java.util.List but found JSON object"
        "Book"          | '{"kind": "not a kind"}' | "invalid enum value not a kind for Kind"
        "Book"          | '{"kind": 1}'            | "invalid enum value"
        "Book"          | '{"the title": "a"}'     | "invalid GraphQL input field name: the title"
        "Book"          | '{"title": "a"} x'       | "unexpected trailing content at position 15"
        "Book"          | '{"title": "a", 1}'      | "expected string key at position 15"
        "Book"          | '{"title" "a"}'          | "expected ':' at position 9"
        "Book"          | '{"title": "a" "b"}'     | "expected ',' at position 14"
        "Book"          | '{"title": '             | "unexpected end of JSON"
        "Book"          | '{"title": "a"'          | "expected ',' at position 13"
        "Book"          | '{"title": "a'           | "unterminated string"
        "Book"          | '{"title": "a\\'         | "unterminated escape sequence"
        "Book"          | '{"title": "\\x"}'       | "invalid escape \\x"
        "Book"          | '{"title": "\\u00'       | "invalid unicode escape"
        "Book"          | '{"title": "\\u00é9"}'   | "invalid unicode escape"
        "List<Boolean>" | '[tru]'                  | "invalid literal at position 1"
        "List<Integer>" | '[1 2]'                  | "expected ',' at position 3"
    }

    void "the default #value of a #type fails the build"() {
        when:
        compile("test.Api", """
            package test;

            import org.eclipse.microprofile.graphql.*;

            enum Kind { FLIGHT, STRENGTH }

            @io.micronaut.core.annotation.Introspected
            record Page(int number) {
            }

            @GraphQLApi
            public class Api {
                @Query
                public String find(@DefaultValue("${value.replace('"', '\\"')}") $type value) { return ""; }
            }
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        type      | value         | message
        "boolean" | 'yes'         | "@DefaultValue of MicroProfile GraphQL is not valid for parameter value: yes"
        "int"     | 'null'        | "@DefaultValue of MicroProfile GraphQL is not valid for parameter value: null"
        "Integer" | 'one'         | "@DefaultValue of MicroProfile GraphQL is not valid for parameter value: one"
        "Page"    | '[1]'         | "@DefaultValue of MicroProfile GraphQL is not valid for parameter value: [1]"
        "Kind"    | '1st'         | "@DefaultValue for enum parameter value is not a valid GraphQL enum value: 1st"
        "Kind"    | '"1st"'       | "@DefaultValue for enum parameter value is not a valid GraphQL enum value: \"1st\""
        "Kind"    | '"a" or "b"'  | "@DefaultValue for enum parameter value is not a valid GraphQL enum value: \"a\" or \"b\""
    }

    void "a default out of the range of its type fails the build: #value for #type"() {
        when:
        compile("test.Api", api(type, value))

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@DefaultValue of MicroProfile GraphQL " + message)

        where:
        type                          | value                   | message
        "byte"                        | '300'                   | "is not valid for parameter value: 300 is out of the range of byte"
        "Byte"                        | '-129'                  | "is not valid for parameter value: -129 is out of the range of Byte"
        "short"                       | '32768'                 | "is not valid for parameter value: 32768 is out of the range of short"
        "Optional<Short>"             | '40000'                 | "is not valid for parameter value: 40000 is out of the range of Short"
        "int"                         | '2147483648'            | "is not valid for parameter value: 2147483648 is out of the range of int"
        "OptionalInt"                 | '-2147483649'           | "is not valid for parameter value: -2147483649 is out of the range of int"
        "long"                        | '9223372036854775808'   | "is not valid for parameter value: 9223372036854775808 is out of the range of long"
        "Long"                        | '1.5'                   | "is not valid for parameter value: 1.5 is not an integer"
        "java.math.BigInteger"        | '1e1000'                | "is not valid for parameter value: 1e1000 is out of the range of BigInteger"
        "float"                       | '1e300'                 | "is not valid for parameter value: 1e300 is out of the range of float"
        "Double"                      | '-1e400'                | "is not valid for parameter value: -1e400 is out of the range of Double"
        "@Id short"                   | '40000'                 | "is not valid for parameter value: 40000 is out of the range of short"
        "List<Byte>"                  | '[1, 300]'              | "has invalid JSON for parameter value: 300 is out of the range of Byte"
        "short[][]"                   | '[[1], [40000]]'        | "has invalid JSON for parameter value: 40000 is out of the range of short"
        "Page"                        | '{"size": 300}'         | "has invalid JSON for parameter value: 300 is out of the range of byte"
        "Page"                        | '{"code": "300 pages"}' | "has invalid JSON for parameter value: 300 pages is out of the range of Byte"
        '@NumberFormat("0") byte'     | '300'                   | "is not valid for parameter value: 300 is out of the range of byte"
        '@NumberFormat(value = "0.0", locale = "en") int' | '1.5'                   | "is not valid for parameter value: 1.5 is not an integer"
        '@NumberFormat("0") List<Short>' | '["1", 40000]'       | "has invalid JSON for parameter value: 40000 is out of the range of Short"
        '@NumberFormat(value = "#,##0", locale = "de") short' | '40.000' | "is not valid for parameter value: 40.000 is out of the range of short"
        "java.math.BigDecimal"        | '1e1001'                | "is not valid for parameter value: 1e1001 has more than 1000 digits"
    }

    void "a formatted default of as many digits as the application reads is its value, and one of more fails the build: #type"() {
        given:
        String format = "@NumberFormat(value = \"0.#\", locale = \"en\") java.math.$type"

        expect:
        query("{ find }", compile("test.Api", api(format, most))) == [find: result]

        when:
        compile("test.Api", api(format, tooMany))

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@DefaultValue of MicroProfile GraphQL is not valid for parameter value: " + message)

        where:
        type         | most                   | result     | tooMany                | message
        "BigDecimal" | "1" * 1000             | "1" * 1000 | "1" * 1001             | "1" * 1001 + " has more than 1000 digits"
        "BigDecimal" | "0." + "0" * 999 + "1" | "1E-1000"  | "0." + "0" * 1000 + "1" | "0." + "0" * 1000 + "1 has more than 1000 digits"
        "BigInteger" | "1" * 1000             | "1" * 1000 | "0" * 1016 + "1"       | "a formatted number has 1016 characters at most"
        "BigInteger" | "1." + "0" * 999       | "1"        | "1." + "0" * 1000      | "1." + "0" * 1000 + " has more than 1000 digits"
    }

    void "a default out of the range of the type of an input field fails the build"() {
        when:
        compile("test.Api", api("Filter", '{}', '@DefaultValue("300") Optional<Byte> level'))

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@DefaultValue of MicroProfile GraphQL is not valid for field level: 300 is out of the range of Byte")
    }

    void "a default at the end of the range of its type is its value: #value for #type"() {
        expect:
        query("{ find }", compile("test.Api", api(type, value))) == [find: result]

        where:
        type                   | value                            | result
        "byte"                 | '-128'                           | "-128"
        "short"                | ' 32767 '                        | "32767"
        "long"                 | '-9223372036854775808'           | "-9223372036854775808"
        "java.math.BigInteger" | '9223372036854775808'            | "9223372036854775808"
        "long"                 | '1.5e2'                          | "150"
        "float"                | '3.4028235e38'                   | "3.4028235E38"
        "List<Byte>"           | '[127, null]'                    | "[127, null]"
        "Page"                 | '{"size": 127, "code": "1 pages"}' | "Page[size=127, code=1]"
        '@NumberFormat("0") byte' | '127'                         | "127"
    }

    void "a default that the application may read otherwise is left to it: #value for #type"() {
        when:
        Path api = compileWithOptions("test.Api", api(type, value), ["-Amicronaut.graphql.schema.scalars=java.lang.Short=Level"])

        then:
        AstPrinter.printAst(argument(new SchemaParser().parse(schema(api)), "find", "value").defaultValue) == literal

        where:
        type                          | value      | literal
        '@io.micronaut.graphql.annotation.GraphQLScalar("Level") byte' | '300' | '300'
        "Short"                       | '40000'    | '40000'
        "List<Short>"                 | '[40000]'  | '[40000]'
        '@NumberFormat("#,##0") short' | '40,000'  | '"40,000"'
    }

    void "the default #value of #type does not parse, which fails the build"() {
        when:
        compile("test.Api", api(type, value))

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@DefaultValue of MicroProfile GraphQL " + message)

        where:
        type                                         | value                    | message
        "LocalDate"                                  | '31.01.2020'             | "is not valid for parameter value: 31.01.2020 is not an ISO-8601 LocalDate"
        "LocalTime"                                  | '10:15:30Z'              | "is not valid for parameter value: 10:15:30Z is not an ISO-8601 LocalTime"
        "OffsetTime"                                 | '10:15:30'               | "is not valid for parameter value: 10:15:30 is not an ISO-8601 OffsetTime"
        "LocalDateTime"                              | '2020-01-31T10:15Z'      | "is not valid for parameter value: 2020-01-31T10:15Z is not an ISO-8601 LocalDateTime"
        "Optional<OffsetDateTime>"                   | '2020-01-31T10:15'       | "is not valid for parameter value: 2020-01-31T10:15 is not an ISO-8601 OffsetDateTime"
        "ZonedDateTime"                              | '2020-01-31T10:15+01:00[Europe/Paris]' | "is not valid for parameter value: 2020-01-31T10:15+01:00[Europe/Paris] is not an ISO-8601 ZonedDateTime"
        "Instant"                                    | '2020-01-31'             | "is not valid for parameter value: 2020-01-31 is not an ISO-8601 Instant"
        "UUID"                                       | '7'                      | "is not valid for parameter value: 7 is not a UUID"
        "@Id UUID"                                   | '7'                      | "is not valid for parameter value: 7 is not a UUID"
        "List<LocalDate>"                            | '["2020-01-31", "2020"]' | "has invalid JSON for parameter value: 2020 is not an ISO-8601 LocalDate"
        "Trip"                                       | '{"start": "Monday"}'    | "has invalid JSON for parameter value: Monday is not an ISO-8601 LocalDate"
        "Trip"                                       | '{"end": "2020-01-31"}'  | "has invalid JSON for parameter value: 2020-01-31 does not parse as LocalDate in the format 'dd.MM.yyyy'"
        '@DateFormat("dd.MM.yyyy") LocalDate'        | '2020-01-31'             | "is not valid for parameter value: 2020-01-31 does not parse as LocalDate in the format 'dd.MM.yyyy'"
        '@DateFormat("HH:mm") LocalDate'             | '10:15'                  | "is not valid for parameter value: 10:15 does not parse as LocalDate in the format 'HH:mm'"
        '@DateFormat(value = "d MMMM yyyy", locale = "de") LocalDate' | '31 January 2020' | "is not valid for parameter value: 31 January 2020 does not parse as LocalDate in the format 'd MMMM yyyy'"
        '@DateFormat("dd.MM.yyyy") List<LocalDate>'  | '["31.01.2020", "x"]'    | "has invalid JSON for parameter value: x does not parse as LocalDate in the format 'dd.MM.yyyy'"
        '@jakarta.json.bind.annotation.JsonbDateFormat("HH.mm") LocalTime' | '10:15' | "is not valid for parameter value: 10:15 does not parse as LocalTime in the format 'HH.mm'"
        '@jakarta.json.bind.annotation.JsonbDateFormat LocalDate' | '31.01.2020' | "is not valid for parameter value: 31.01.2020 is not an ISO-8601 LocalDate"
        '@NumberFormat(value = "0 pages", locale = "en") int' | '12'             | "is not valid for parameter value: 12 does not match the number format '0 pages'"
        '@DateFormat(value = "yyyy-MM-dd", locale = "en") Date' | 'yesterday'    | "is not valid for parameter value: yesterday does not parse as Date in the format 'yyyy-MM-dd'"
        '@DateFormat("yyyy-MM-dd") Date'                      | 'yesterday'      | "is not valid for parameter value: yesterday does not parse as Date in the format 'yyyy-MM-dd'"
        '@DateFormat(value = "d MMMM yyyy", locale = "de") List<Date>' | '["31 January 2020"]' | "has invalid JSON for parameter value: 31 January 2020 does not parse as Date in the format 'd MMMM yyyy'"
    }

    void "a default of #type that parses is its value: #value"() {
        expect:
        query("{ find }", compile("test.Api", api(type, value))) == [find: result]

        where:
        type                                  | value                                    | result
        "LocalDate"                           | ' 2020-01-31 '                           | "2020-01-31"
        "LocalTime"                           | '10:15'                                  | "10:15"
        "OffsetTime"                          | '10:15:30+01:00'                         | "10:15:30+01:00"
        "LocalDateTime"                       | '2020-01-31T10:15'                       | "2020-01-31T10:15"
        "OffsetDateTime"                      | '2020-01-31T10:15Z'                      | "2020-01-31T10:15Z"
        "Instant"                             | '2020-01-31T10:15+01:00'                 | "2020-01-31T09:15:00Z"
        "UUID"                                | ' 123e4567-e89b-12d3-a456-426614174000 ' | "123e4567-e89b-12d3-a456-426614174000"
        "Trip"                                | '{"start": "2020-01-31", "end": "01.02.2020"}' | "Trip[start=2020-01-31, end=2020-02-01]"
        '@DateFormat("dd.MM.yyyy") LocalDate' | '31.01.2020'                             | "2020-01-31"
        '@DateFormat(value = "d MMMM yyyy", locale = "de") LocalDate' | '31 Januar 2020' | "2020-01-31"
    }

    void "a default of a Date that the application reads is its value: #value"() {
        expect: "in the time zone of the application, which the text of a Date names"
        (query("{ find }", compile("test.Api", api(type, value))).find as String).startsWith("Fri Jan 31 00:00:00 ")

        where:
        type                                                    | value
        '@DateFormat(value = "yyyy-MM-dd", locale = "en") Date' | '2020-01-31'
        // SimpleDateFormat, with which Micronaut parses a Date, reads the text up to the end of the date
        '@DateFormat("yyyy-MM-dd") Date'                        | '2020-01-31, a Friday'
        '@DateFormat(value = "d MMMM yyyy", locale = "de") Date' | '31 Januar 2020'
    }

    void "a date that the application may read otherwise is left to it: #value for #type"() {
        when:
        Path api = compileWithOptions("test.Api", api(type, value), ["-Amicronaut.graphql.schema.scalars=java.time.LocalTime=Clock, java.net.URI=Url"])

        then:
        AstPrinter.printAst(argument(new SchemaParser().parse(schema(api)), "find", "value").defaultValue) == literal

        where:
        type                                                              | value         | literal
        '@io.micronaut.graphql.annotation.GraphQLScalar("Day") LocalDate' | 'Monday'      | '"Monday"'
        "LocalTime"                                                       | ' noon '      | '" noon "'
        "List<LocalTime>"                                                 | '["noon"]'    | '["noon"]'
        '@DateFormat("d MMMM yyyy") LocalDate'                            | '1 Mai 2020'  | '"1 Mai 2020"'
        '@DateFormat("d MMMM yyyy") Date'                                 | '1 Mai 2020'  | '"1 Mai 2020"'
        '@NumberFormat("0 pages") int'                                    | '12'          | '"12"'
        "java.net.URI"                                                    | ' a b '       | '" a b "'
    }

    private static String api(String type, String value, String filter = "Integer limit") {
        return """
            package test;

            import java.time.*;
            import java.util.*;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            record Page(byte size, @NumberFormat("0 pages") Byte code) {
            }

            @io.micronaut.core.annotation.Introspected
            record Trip(LocalDate start, @DateFormat("dd.MM.yyyy") LocalDate end) {
            }

            @io.micronaut.core.annotation.Introspected
            record Filter($filter) {
            }

            @GraphQLApi
            public class Api {
                @Query
                public String find(@DefaultValue("${value.replace('"', '\\"')}") $type value) { return String.valueOf(value); }
            }
            """
    }

    private static InputValueDefinition argument(TypeDefinitionRegistry registry, String fieldName, String name) {
        ObjectTypeDefinition query = (ObjectTypeDefinition) registry.getType("Query").orElseThrow()
        query.fieldDefinitions.find { it.name == fieldName }.inputValueDefinitions.find { it.name == name }
    }
}
