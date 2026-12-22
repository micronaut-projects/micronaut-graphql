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


import java.nio.file.Files
import java.nio.file.Path

class MicroProfileIdSpec extends CompilingSpec {

    void "@Id on #type is an ID"() {
        given: "no schema files, so the schema is generated"

        when:
        String sdl = buildAndReadResourceAsString(GENERATED, """
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Hero {
                @Id
                private $type key;
                public $type getKey() { return key; }
                public void setKey($type key) { this.key = key; }
            }

            @GraphQLApi
            class Api {
                @Query
                public Hero hero(@Id $type key) { return null; }
            }
            """)

        then:
        sdl.contains("hero(key: $expected): Hero")
        sdl.contains("key: $expected\n")

        where:
        type                         | expected
        "String"                     | "ID"
        "long"                       | "ID!"
        "Integer"                    | "ID"
        "java.util.UUID"             | "ID"
        "java.math.BigInteger"       | "ID"
        "java.util.List<String>"     | "[ID]"
        "java.util.Optional<Long>"   | "ID"
    }

    void "@Id on a query that gives its value later is an ID of the value"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import java.util.UUID;
            import java.util.concurrent.CompletableFuture;
            import java.util.concurrent.CompletionStage;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                @Id
                public CompletionStage<UUID> key() {
                    return CompletableFuture.completedFuture(UUID.fromString("123e4567-e89b-12d3-a456-426614174000"));
                }
            }
            ''')

        then:
        schema(api).contains("key: ID\n")

        expect:
        query('{ key }', api) == [key: "123e4567-e89b-12d3-a456-426614174000"]
    }

    void "@Id on a query that gives a value of another type later fails the build"() {
        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                @Id
                public java.util.concurrent.CompletionStage<Double> key() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@Id of MicroProfile GraphQL is allowed on a String, an integer type")
        e.message.contains("not on java.lang.Double")
    }

    void "@Id on a suspend function, as kapt writes its stub, is an ID of the value that its continuation takes"() {
        expect:
        schema(compile("test.Api", suspendFunction("Long"))).contains("key: ID\n")

        when:
        compile("test.Api", suspendFunction("Double"))

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@Id of MicroProfile GraphQL is allowed on a String, an integer type")
        e.message.contains("not on java.lang.Double")
    }

    private static String suspendFunction(String type) {
        return """
            package test;

            import kotlin.coroutines.Continuation;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                // suspend fun key(): $type
                @Query
                @Id
                public Object key(Continuation<? super $type> \$completion) { return null; }
            }
            """
    }

    void "@Id on #position of type #type fails the build"() {
        when:
        buildBeanDefinition('test.Api', """
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Hero {
                ${position == "a field" ? "@Id" : ""}
                private $type key;
                ${position == "a getter" ? "@Id" : ""}
                public $type getKey() { return key; }
                ${position == "a setter" ? "@Id" : ""}
                public void setKey($type key) { this.key = key; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public Hero hero() { return null; }

                ${position == "a query" ? "@Id" : ""}
                @Query
                public $type key() { return null; }

                @Query
                public String find(${position == "an argument" ? "@Id" : ""} $type key) { return ""; }
            }
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@Id of MicroProfile GraphQL is allowed on a String, an integer type")
        e.message.contains("not on $leaf")

        where:
        position      | type                                | leaf
        "a field"     | "java.time.LocalDate"               | "java.time.LocalDate"
        "a getter"    | "Double"                            | "java.lang.Double"
        "a setter"    | "java.util.List<java.lang.Boolean>" | "java.lang.Boolean"
        "a query"     | "java.math.BigDecimal"              | "java.math.BigDecimal"
        "an argument" | "java.util.Optional<Object>"        | "java.lang.Object"
        "a query"     | "org.reactivestreams.Publisher<Double>" | "java.lang.Double"
        "an argument" | "java.util.List"                    | "java.lang.Object"
    }
}
