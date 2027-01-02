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
package io.micronaut.graphql.incremental

import org.gradle.testkit.runner.TaskOutcome

/**
 * Kotlin resolver contracts, compiled with KSP or kapt, which see the methods of a class and of its
 * interfaces differently than javac does.
 */
class KotlinContractSpec extends AbstractSampleSpec {

    void sample(String tool) {
        settings()
        file("gradle.properties", """
            org.gradle.jvmargs=-Xmx1g
            kotlin.compiler.execution.strategy=in-process
            """)
        boolean ksp = tool == "ksp"
        file("build.gradle", """
            plugins {
                id 'org.jetbrains.kotlin.jvm' version '${kotlinVersion()}'
                id '${ksp ? "com.google.devtools.ksp" : "org.jetbrains.kotlin.kapt"}' version '${ksp ? kspVersion() : kotlinVersion()}'
            }
            dependencies {
                ${tool} ${files(ksp ? "ksp" : "processor")}
                implementation ${files("compile")}
                implementation ${files("runtime")}
            }
            ${ksp ? "ksp { arg('micronaut.graphql.schema.dir', file('src/main/resources/graphql').path) }" : ""}
            """)
    }

    void contract(String parameters, String arguments) {
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { find(${arguments}): String! one(id: String!): String! named(name: String!): String! }
            """)
        file("src/main/kotlin/app/Contract.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            interface Contract<T> {
                @Query fun find(${parameters}): String
                @Query suspend fun one(id: T): String
            }
            """)
    }

    void "with KSP, a class that implements its contract compiles, and one that misses an argument says so"() {
        given:
        sample("ksp")
        contract("id: T", "id: String!")
        // each method has another one of its name, so that the processor compares them
        file("src/main/kotlin/app/Api.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class Api : Contract<String> {
                override fun find(id: String): String = "\$id"
                override suspend fun one(id: String): String = "\$id"

                fun find(id: String, other: Int, more: Int): String = find(id + other + more)
                fun one(): String = ""
            }

            interface Named {
                @Query fun named(name: String): String
            }

            open class Base {
                fun named(name: String): String = name
            }

            @GraphQLApi
            open class NamedApi : Base(), Named {
                fun named(): String = ""
            }
            """)

        expect:
        build("compileKotlin").task(":compileKotlin").outcome == TaskOutcome.SUCCESS

        when:
        contract("id: T, note: String?", "id: String!, note: String")
        def result = fail("compileKotlin")

        then:
        result.output.contains("No method of app.Api takes the annotations of String find(")
        result.output.contains("has other parameters")
        !result.output.contains("does not implement the resolver method")
    }

    void "with #tool, a class that implements its contract is not said not to: #why"() {
        given:
        sample(tool)
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { find(id: ${type}!): String! other: String! }
            """)
        file("src/main/kotlin/app/Api.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            ${source}
            """)

        when:
        def result = fail("compileKotlin")

        then:
        result.output.contains(message)
        !result.output.contains("does not implement")
        result.output.contains("takes the annotations of") == said

        where:
        tool   | why                            | type  | said  | source | message
        "kapt" | "a primitive type argument"    | "Int" | false | """
            interface Contract<T> { @Query fun find(id: T): String }

            @GraphQLApi
            open class Api : Contract<Int> {
                override fun find(id: Int): String = ""
            }
            """ | "With kapt, app.Api takes no resolver annotations from interfaces. Use KSP, repeat the annotations of app.Contract.find"
        "ksp"  | "by delegation, with overloads" | "ID"  | true  | """
            interface Contract { @Query fun find(id: String): String }

            class Delegate : Contract {
                override fun find(id: String): String = id
            }

            @GraphQLApi
            open class Api : Contract by Delegate() {
                fun find(id: Int): String = ""
            }
            """ | "With KSP, override a method that the class implements by delegation"
        "kapt" | "an argument added"            | "ID"  | false | """
            interface Contract { @Query fun find(id: String, note: String?): String }

            @GraphQLApi
            open class Api : Contract {
                fun find(id: String): String = id
            }
            """ | "With kapt, app.Api takes no resolver annotations from interfaces, app.Contract.find included. Use KSP"
        "ksp"  | "a value class type argument"  | "ID"  | false | """
            @JvmInline
            value class Id(val value: String)

            interface Contract<T> { @Query("find") fun find(id: T): String }

            @GraphQLApi
            open class Api : Contract<Id> {
                override fun find(id: Id): String = id.value

                fun find(): String = ""
            }
            """ | "No resolver method resolves the field Query.other"
    }
}
