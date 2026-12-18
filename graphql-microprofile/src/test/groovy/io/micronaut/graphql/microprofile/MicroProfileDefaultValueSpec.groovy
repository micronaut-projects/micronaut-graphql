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

    private static InputValueDefinition argument(TypeDefinitionRegistry registry, String fieldName, String name) {
        ObjectTypeDefinition query = (ObjectTypeDefinition) registry.getType("Query").orElseThrow()
        query.fieldDefinitions.find { it.name == fieldName }.inputValueDefinitions.find { it.name == name }
    }
}
