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
 * Kotlin resolver contracts that javac does not see as implemented in the stubs of kapt, as for a
 * {@code List<T>} parameter: the class would take no annotations and inherit no access rule, so the
 * build fails. KSP sees what they implement. The modules are code-first, in which nothing else
 * would tell that a field is missing.
 */
class KotlinHiddenContractSpec extends AbstractSampleSpec {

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
            ${ksp ? "ksp" : "kapt { arguments"} { arg('micronaut.graphql.schema.mode', 'code-first') }${ksp ? "" : " }"}
            """)
    }

    /**
     * @param repeated the annotations that the methods that kapt hides declare themselves
     * @param secured  the access annotation that they declare besides
     */
    void sources(String repeated, String secured = "") {
        file("src/main/kotlin/app/Api.kt", """
            package app

            import io.micronaut.graphql.annotation.*
            import io.micronaut.security.annotation.Secured

            @Secured("ADMIN")
            @java.lang.annotation.Inherited
            annotation class AdminOnly

            interface Weak<T> {
                @Secured("ADMIN") @Query fun weak(ids: List<T>): String
            }

            interface Open<T> {
                @Secured("ADMIN") @Query fun open(ids: List<T>): String
            }

            interface Stereotype<T> {
                @AdminOnly @Query fun stereotype(ids: List<T>): String
            }

            // javac matches the method to the weaker rule of the second interface only
            interface Admin<T> {
                @Secured("ADMIN") @Query fun both(ids: List<T>): String
            }

            interface Anonymous {
                @Secured("isAnonymous()") fun both(ids: List<String>): String
            }

            interface Primitive<T> {
                @Query fun primitive(id: T): String
            }

            interface InBase<T> {
                @Query fun inBase(ids: List<T>): String
            }

            @Secured("isAuthenticated()")
            @GraphQLApi
            open class WeakApi : Weak<String> {
                ${repeated} ${secured}
                override fun weak(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class OpenApi : Open<String> {
                ${repeated} ${secured}
                override fun open(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class StereotypeApi : Stereotype<String> {
                ${repeated} ${secured}
                override fun stereotype(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class BothApi : Anonymous, Admin<String> {
                ${repeated} ${secured}
                override fun both(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class PrimitiveApi : Primitive<Int> {
                ${repeated}
                override fun primitive(id: Int): String = ""
            }

            open class PlainBase {
                ${repeated}
                fun inBase(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class BaseApi : PlainBase(), InBase<String>

            // what javac matches: a method beside an overload, one of a sibling, and a default method

            interface Overloaded {
                @Query fun overloaded(ids: List<String>): String
            }

            interface Sibling<T> {
                @Query fun sibling(id: T): String

                @Query fun byDefault(id: String): String = id
            }

            @GraphQLApi
            open class MatchedApi : Overloaded, Sibling<String> {
                override fun overloaded(ids: List<String>): String = ""

                fun overloaded(id: Int): String = ""

                override fun sibling(id: String): String = id

                fun sibling(ids: List<String>): String = ""
            }
            """)
    }

    // kapt leaves a method with a mangled name out of its stubs, so repeating annotations on it does nothing
    void valueClass() {
        file("src/main/kotlin/app/ValueApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @JvmInline
            value class Id(val value: String)

            interface Value<T> {
                @Query fun value(id: T): String
            }

            @GraphQLApi
            open class ValueApi : Value<Id> {
                override fun value(id: Id): String = id.value
            }
            """)
    }

    static List<String> hidden(String output) {
        return output.findAll(/kapt hides whether [^\r\n]*/).unique().sort()
    }

    static String message(String type, String method, String contract) {
        return "kapt hides whether app.${type} implements ${method} of app.${contract}: use KSP or repeat its annotations"
    }

    void "with kapt, the build fails for a contract method that javac does not see as implemented"() {
        given:
        sample("kapt")
        sources("")
        valueClass()

        expect:
        hidden(fail("compileKotlin").output) == [
                message("BaseApi", "inBase", "InBase"),
                message("BothApi", "both", "Admin"),
                message("OpenApi", "open", "Open"),
                message("PrimitiveApi", "primitive", "Primitive"),
                message("StereotypeApi", "stereotype", "Stereotype"),
                message("ValueApi", "value", "Value"),
                message("WeakApi", "weak", "Weak"),
        ]

        when: "the methods repeat the annotations, which a value class does not allow"
        delete("src/main/kotlin/app/ValueApi.kt")
        sources("@Query", '@Secured("ADMIN")')

        then:
        build("compileKotlin").task(":compileKotlin").outcome == TaskOutcome.SUCCESS
    }

    void "KSP sees what the methods implement"() {
        given:
        sample("ksp")
        sources("")

        expect:
        build("compileKotlin").task(":compileKotlin").outcome == TaskOutcome.SUCCESS
    }
}
