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

import java.nio.file.Files

/**
 * A Kotlin module with the resolvers of MicroProfile GraphQL, compiled with KSP, compiled again
 * after an edit of a file that has no resolver.
 */
class MicroProfileKspSpec extends AbstractSampleSpec {

    void setup() {
        settings()
        file("gradle.properties", """
            org.gradle.jvmargs=-Xmx1g
            kotlin.compiler.execution.strategy=in-process
            ksp.incremental=true
            """)
        file("build.gradle", """
            plugins {
                id 'org.jetbrains.kotlin.jvm' version '${kotlinVersion()}'
                id 'com.google.devtools.ksp' version '${kspVersion()}'
            }
            dependencies {
                ksp ${files("ksp")}
                implementation ${files("compile")}
            }
            ksp {
                arg('micronaut.graphql.schema.mode', 'code-first')
            }
            """)
        file("src/main/kotlin/app/Hero.kt", """
            package app

            @io.micronaut.core.annotation.Introspected
            data class Hero(val name: String)
            """)
        file("src/main/kotlin/app/HeroApi.kt", """
            package app

            import org.eclipse.microprofile.graphql.GraphQLApi
            import org.eclipse.microprofile.graphql.Query
            import org.eclipse.microprofile.graphql.Source

            @GraphQLApi
            open class HeroApi {
                @Query
                open fun getHero(): Hero = Hero("Batman")

                open fun getRank(@Source hero: Hero): Int = 1
            }
            """)
        unrelated("hello")
    }

    void unrelated(String greeting) {
        file("src/main/kotlin/app/Unrelated.kt", """
            package app

            class Unrelated {
                fun hello(): String = "${greeting}"
            }
            """)
    }

    void "the schema is mapped as MicroProfile GraphQL names it, also when only a file that is no resolver changes"() {
        given:
        build("compileKotlin")
        String first = generatedSchema()

        when:
        unrelated("hi")
        def result = build("compileKotlin", "--info")

        then: "the query is named as a getter is, and the method with a @Source is a field of the source's type"
        result.task(":compileKotlin").outcome == TaskOutcome.SUCCESS
        first.contains("type Query {\n  hero: Hero!\n}")
        first.contains("type Hero {\n  name: String!\n  rank: Int!\n}")
        generatedSchema() == first
    }

    void "@Id on a suspend function is an ID of the value that it gives, and fails the build if that is of another type"() {
        when:
        key("Long")
        build("compileKotlin")

        then:
        generatedSchema().contains("  key: ID!\n")

        when:
        key("Double")
        def result = fail("compileKotlin")

        then:
        result.output.contains("@Id of MicroProfile GraphQL is allowed on a String, an integer type")
        result.output.contains("not on double")
    }

    void key(String type) {
        file("src/main/kotlin/app/KeyApi.kt", """
            package app

            import org.eclipse.microprofile.graphql.GraphQLApi
            import org.eclipse.microprofile.graphql.Id
            import org.eclipse.microprofile.graphql.Query

            @GraphQLApi
            open class KeyApi {
                @Query
                @Id
                open suspend fun key(): ${type} = ${type == "Long" ? "7L" : "7.0"}
            }
            """)
    }

    /**
     * @return the schema that the processor generated for the module
     */
    String generatedSchema() {
        Set<String> schemas = Files.walk(projectDir.resolve("build"))
                .filter { it.toString().contains("META-INF/micronaut/graphql/generated/") && it.fileName.toString() == "schema.graphqls" }
                .filter { !it.toString().contains("kspCaches") }
                .collect { Files.readString(it) } as Set
        assert schemas.size() == 1: schemas
        return schemas.first()
    }
}
