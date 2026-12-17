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

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.TaskOutcome

import java.nio.file.Files
import java.nio.file.Path

/**
 * A Kotlin module compiled with the processor under Gradle, with KSP or kapt, compiled again after
 * an edit.
 */
class KotlinIncrementalSpec extends AbstractSampleSpec {

    void sample(String tool) {
        settings()
        file("gradle.properties", """
            org.gradle.jvmargs=-Xmx1g
            kotlin.compiler.execution.strategy=in-process
            ksp.incremental=true
            ksp.incremental.log=true
            kapt.incremental.apt=true
            """)
        if (tool == "ksp") {
            file("build.gradle", """
                plugins {
                    id 'org.jetbrains.kotlin.jvm' version '${kotlinVersion()}'
                    id 'com.google.devtools.ksp' version '${kspVersion()}'
                }
                dependencies {
                    ksp ${files("ksp")}
                    implementation ${files("compile")}
                }

                abstract class GraphQLSchemaDir implements CommandLineArgumentProvider {
                    @InputDirectory
                    @PathSensitive(PathSensitivity.RELATIVE)
                    abstract DirectoryProperty getDir()

                    @Override
                    Iterable<String> asArguments() {
                        return ["micronaut.graphql.schema.dir=" + dir.get().asFile.absolutePath]
                    }
                }

                ksp {
                    arg(objects.newInstance(GraphQLSchemaDir).tap {
                        dir = layout.projectDirectory.dir("src/main/resources/graphql")
                    })
                }
                """)
        } else {
            file("build.gradle", """
                plugins {
                    id 'org.jetbrains.kotlin.jvm' version '${kotlinVersion()}'
                    id 'org.jetbrains.kotlin.kapt' version '${kotlinVersion()}'
                }
                dependencies {
                    kapt ${files("processor")}
                    implementation ${files("compile")}
                }
                kapt {
                    arguments {
                        arg("micronaut.processing.incremental", "true")
                    }
                }
                tasks.matching { it.name == 'kaptKotlin' }.configureEach {
                    inputs.dir('src/main/resources/graphql').withPropertyName('graphqlSchema')
                }
                """)
        }
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! count: Int! }
            type Book { title: String! }
            """)
        file("src/main/kotlin/app/Book.kt", """
            package app

            @io.micronaut.core.annotation.Introspected
            data class Book(val title: String)
            """)
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class BookApi {
                @Query
                open fun books(): List<Book> = listOf()
            }
            """)
        countApi(true)
        unrelated("hello")
    }

    void countApi(boolean withCount) {
        file("src/main/kotlin/app/CountApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class CountApi {
                ${withCount ? "@Query open fun count(): Int = 1" : ""}
            }
            """)
    }

    void unrelated(String greeting) {
        file("src/main/kotlin/app/Unrelated.kt", """
            package app

            class Unrelated {
                fun hello(): String = "${greeting}"
            }
            """)
    }

    void "with #tool, the first build compiles"() {
        given:
        sample(tool)

        when:
        def result = build("compileKotlin", "--info")
        report(result)

        then:
        result.task(":compileKotlin").outcome == TaskOutcome.SUCCESS
        moduleClass().contains("@query.count")
        moduleClass().contains("@query.books")

        and: "the generated class of the module builds the schema and lists both resolver methods"
        schemaClass().contains("app.BookApi")
        schemaClass().contains("app.CountApi")
        schemaClass().contains("Query")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, an edit of a class that is no resolver compiles incrementally, and the module still binds both resolvers"() {
        given:
        sample(tool)
        build("compileKotlin")

        when:
        unrelated("hi")
        def result = build("compileKotlin", "--info")
        report(result)
        printLogs()

        then: "the processor and the Kotlin compiler run incrementally"
        result.task(":compileKotlin").outcome == TaskOutcome.SUCCESS
        !result.output.contains("Non-incremental compilation will be performed")
        !result.output.contains("require a full rebuild for incremental task ':" + tool + "Kotlin'")
        tool != "ksp" || dirtySet().contains("Dirty:\n  src/main/kotlin/app/Unrelated.kt\n\nDirty / All: 25.00%")

        and: "the module still binds the resolvers of the files that did not change"
        moduleClass().contains("@query.count")
        moduleClass().contains("@query.books")
        schemaClass().contains("app.BookApi")
        schemaClass().contains("app.CountApi")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, a new SDL field and its resolver are in the generated class of the module"() {
        given:
        sample(tool)
        build("compileKotlin")

        when:
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! count: Int! total: Int! }
            type Book { title: String! }
            """)
        file("src/main/kotlin/app/CountApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class CountApi {
                @Query open fun count(): Int = 1
                @Query open fun total(): Int = 2
            }
            """)
        def result = build("compileKotlin", "--info")
        report(result)

        then:
        moduleClass().contains("@query.total")
        schemaClass().contains("total")
        schemaClass().contains("app.BookApi")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, an SDL file and its resolver removed leave no output of the module as it was"() {
        given:
        sample(tool)
        addExtra("kotlin")
        build("compileKotlin")
        String before = moduleId()
        assert schemaClass().contains("graphql/extra.graphqls")
        assert schemaClass().contains("app.ExtraApi")

        when:
        delete("src/main/resources/graphql/extra.graphqls")
        delete("src/main/kotlin/app/ExtraApi.kt")
        def result = build("compileKotlin", "--info")
        report(result)

        then:
        assertExtraRemoved(before)
        !schemaClass().contains("extra")
        !schemaClass().contains("ExtraApi")
        !moduleClass().contains("extra")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, a resolver removed fails the build"() {
        given:
        sample(tool)
        build("compileKotlin")

        when:
        countApi(false)
        def result = fail("compileKotlin", "--info")
        report(result)
        printLogs()

        then: "the resolvers of the files that did not change count, and the error names where the SDL defines the field"
        result.output.contains("graphql/schema.graphqls:2:30: No resolver method resolves the field Query.count")
        !result.output.contains("Query.books")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, an SDL field renamed fails the build"() {
        given:
        sample(tool)
        build("compileKotlin")

        when:
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! total: Int! }
            type Book { title: String! }
            """)
        def result = fail("compileKotlin", "--info")
        report(result)

        then: "the error names where the SDL defines the type, with KSP as with kapt"
        result.output.contains("graphql/schema.graphqls:2:1: The schema has no field Query.count for CountApi.count to resolve")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, a code-first module generates its schema from every resolver, also when only a file that is no resolver changes"() {
        given: "no SDL files, in a module that says it is code first, as its schema directory is set"
        sample(tool)
        Files.delete(projectDir.resolve("src/main/resources/graphql/schema.graphqls"))
        Path buildFile = projectDir.resolve("build.gradle")
        Files.writeString(buildFile, Files.readString(buildFile) + (tool == "ksp"
                ? "\nksp { arg('micronaut.graphql.schema.mode', 'code-first') }\n"
                : "\nkapt { arguments { arg('micronaut.graphql.schema.mode', 'code-first') } }\n"))
        file("src/main/kotlin/app/ShelfApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @io.micronaut.core.annotation.Introspected
            data class Shelf(val labels: List<String?>, val note: String?)

            @GraphQLApi
            open class ShelfApi {
                @Query
                open fun shelves(): List<Shelf?> = listOf()
            }
            """)
        build("compileKotlin")
        String first = generatedSchema()

        when:
        unrelated("hi")
        def result = build("compileKotlin", "--info")
        report(result)

        then: "the schema has the root fields of both classes, before and after"
        result.task(":compileKotlin").outcome == TaskOutcome.SUCCESS
        // Kotlin compiles no nullability annotation onto a type argument: KSP gives its nullability,
        // but with kapt the elements are nullable
        first.contains("type Query {\n  books: [${element}]!\n  count: Int!\n  shelves: [Shelf]!\n}")
        first.contains("type Book {\n  title: String!\n}")
        first.contains("type Shelf {\n  labels: [String]!\n  note: String\n}")
        generatedSchema() == first
        moduleClass().contains("@query.count")
        moduleClass().contains("@query.books")

        where:
        tool   | element
        "ksp"  | "Book!"
        "kapt" | "Book"
    }

    void "with #tool, the KDoc of a code-first module describes its generated schema"() {
        given: "a code-first module whose classes and functions have KDoc"
        sample(tool)
        Files.delete(projectDir.resolve("src/main/resources/graphql/schema.graphqls"))
        Path buildFile = projectDir.resolve("build.gradle")
        Files.writeString(buildFile, Files.readString(buildFile) + (tool == "ksp"
                ? "\nksp { arg('micronaut.graphql.schema.mode', 'code-first') }\n"
                : "\nkapt { arguments { arg('micronaut.graphql.schema.mode', 'code-first') } }\n"))
        file("src/main/kotlin/app/Book.kt", """
            package app

            /**
             * A published book.
             *
             * @property title the title of the book
             */
            @io.micronaut.core.annotation.Introspected
            data class Book(val title: String)
            """)
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class BookApi {
                /**
                 * Lists the [Book]s, with `code`.
                 *
                 * @param first at most this many
                 */
                @Query
                open fun books(first: Int?): List<Book> = listOf()

                /**
                 * Finds a [Book].
                 *
                 * @param[title] the exact title
                 */
                @Query
                open fun book(title: String): Book? = null
            }
            """)

        when:
        def result = build("compileKotlin", "--info")
        report(result)
        String schema = generatedSchema()

        then: "the main description of the KDoc describes a type or field, its @property tags the constructor properties, and its @param tags the arguments"
        schema.contains('"A published book."\ntype Book {\n  "the title of the book"\n  title: String!\n}')
        schema.contains("  \"Lists the Books, with `code`.\"\n  books(\n    \"at most this many\"\n    first: Int\n  ): [${element}]!\n")
        // KDoc's @param[name] form
        schema.contains('  "Finds a Book."\n  book(\n    "the exact title"\n    title: String!\n  ): Book\n')

        where: "KSP gives the nullability of a type argument, and kapt none"
        tool   | element
        "ksp"  | "Book!"
        "kapt" | "Book"
    }

    /**
     * @return the schema that the processor generated for the module
     */
    String generatedSchema() {
        // the processor's output, and its copies in the compiler's output
        Set<String> schemas = Files.walk(projectDir.resolve("build"))
                // a path on Windows separates its names with backslashes
                .filter { it.toString().replace('\\', '/').contains("META-INF/micronaut/graphql/generated/") && it.fileName.toString() == "schema.graphqls" }
                .filter { !it.toString().contains("kspCaches") }
                .collect { Files.readString(it) } as Set
        assert schemas.size() == 1: schemas
        return schemas.first()
    }

    String dirtySet() {
        return Files.readString(projectDir.resolve("build/kspCaches/main/logs/kspDirtySet.log"))
    }

    void printLogs() {
        Path logs = projectDir.resolve("build/kspCaches/main/logs")
        if (Files.isDirectory(logs)) {
            Files.list(logs).each { println("== " + it.fileName + "\n" + Files.readString(it)) }
        }
    }

    /**
     * @return the constants of the class that the processor generated for the definitions and
     * the resolver methods of the module
     */
    String schemaClass() {
        List<Path> classes = Files.walk(projectDir.resolve("build"))
                .filter { it.fileName.toString().startsWith("GraphQLSchema_") && it.fileName.toString().endsWith(".class") }
                .filter { !it.toString().contains("kspCaches") }
                .toList()
        assert classes.size() == 1: classes
        return new String(Files.readAllBytes(classes[0]), "ISO-8859-1")
    }

    /**
     * @return the constants of the class that the processor generated for the module
     */
    String moduleClass() {
        List<Path> classes = Files.walk(projectDir.resolve("build"))
                .filter { it.fileName.toString().startsWith("GraphQLModule_") && it.fileName.toString().endsWith(".class") }
                .filter { !it.toString().contains("kspCaches") }
                .toList()
        assert classes.size() == 1: classes
        return new String(Files.readAllBytes(classes[0]), "ISO-8859-1")
    }
}
