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
 * Access annotations of Kotlin resolver contracts. KSP gives a method that implements one its
 * {@code @Secured}. With kapt, javac does not see that {@code list(List<String>)} implements
 * {@code list(List<T>)}, so the method inherits none, whatever the rule of its class.
 */
class KotlinContractAccessSpec extends AbstractSampleSpec {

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
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { weak(ids: [String!]!): String! open(ids: [String!]!): String! stereotype(ids: [String!]!): String! }
            """)
    }

    /**
     * @param repeated the annotation that the methods of the classes declare themselves
     */
    void sources(String repeated) {
        file("src/main/kotlin/app/Api.kt", """
            package app

            import io.micronaut.graphql.annotation.*
            import io.micronaut.security.annotation.Secured

            @Secured("ADMIN")
            @java.lang.annotation.Inherited
            annotation class AdminOnly

            interface Weak<T> {
                @Secured("ADMIN") @Query fun weak(@Argument("ids") ids: List<T>): String
            }

            interface Open<T> {
                @Secured("ADMIN") @Query fun open(@Argument("ids") ids: List<T>): String
            }

            interface Stereotype<T> {
                @AdminOnly @Query fun stereotype(@Argument("ids") ids: List<T>): String
            }

            @Secured("isAuthenticated()")
            @GraphQLApi
            open class WeakApi : Weak<String> {
                ${repeated}
                override fun weak(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class OpenApi : Open<String> {
                ${repeated}
                override fun open(ids: List<String>): String = ""
            }

            @GraphQLApi
            open class StereotypeApi : Stereotype<String> {
                ${repeated}
                override fun stereotype(ids: List<String>): String = ""
            }
            """)
    }

    void "with kapt, the build fails unless a method declares the access rule that it does not inherit"() {
        given:
        sample("kapt")
        sources("")

        when:
        def result = fail("compileKotlin")

        then:
        ["Weak.weak", "Open.open", "Stereotype.stereotype"].every {
            result.output.contains("The access annotation of app.${it}, which the resolver method overrides, does not apply to it,"
                    + " as kapt hides from the compiler that it does")
        }

        when: "the method declares a rule, which is the one that applies to it"
        sources('@Query @Secured("ADMIN")')

        then:
        build("compileKotlin").task(":compileKotlin").outcome == TaskOutcome.SUCCESS
    }

    void "with KSP, the methods inherit the access rules"() {
        given:
        sample("ksp")
        sources("")

        expect:
        build("compileKotlin").task(":compileKotlin").outcome == TaskOutcome.SUCCESS
    }
}
