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

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.graphql.processor.GraphQLApiVisitor

import java.nio.file.Files

class MicroProfileIdSpec extends AbstractTypeElementSpec {

    void "@Id on #type is an ID"() {
        given: "no schema files, so the schema is generated"
        System.setProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION, Files.createTempDirectory("schema").toString())

        when:
        String sdl = buildAndReadResourceAsString("META-INF/graphql/schema.graphqls", """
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

        cleanup:
        System.clearProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION)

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
    }
}
