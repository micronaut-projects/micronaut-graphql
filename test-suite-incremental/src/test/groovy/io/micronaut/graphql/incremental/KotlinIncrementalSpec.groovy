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

    /**
     * @param library whether the module depends on a Java library of the same build, which is on
     * its compile classpath
     */
    void sample(String tool, boolean library = false) {
        if (library) {
            settings("lib")
            file("lib/build.gradle", """
                plugins {
                    id 'java-library'
                }
                """)
            helper("")
        } else {
            settings()
        }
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
                    ${library ? "implementation project(':lib')" : ""}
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
                    ${library ? "implementation project(':lib')" : ""}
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

    /**
     * A class of the library that the module does not use.
     */
    void helper(String member) {
        file("lib/src/main/java/lib/Helper.java", """
            package lib;

            public class Helper {
                ${member}
            }
            """)
    }

    void elsewhere(String greeting) {
        file("src/main/kotlin/other/Elsewhere.kt", """
            package other

            class Elsewhere {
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
        tool != "ksp" || dirtyFiles() == ["src/main/kotlin/app/BookApi.kt", "src/main/kotlin/app/CountApi.kt", "src/main/kotlin/app/Unrelated.kt"]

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

    void "with #tool, an edit of a class in a package that has no @GraphQLApi class compiles incrementally, and the module still binds both resolvers"() {
        given:
        sample(tool)
        elsewhere("hello")
        build("compileKotlin")

        when:
        elsewhere("hi")
        def result = build("compileKotlin", "--info")
        report(result)
        printLogs()

        then: "the processor and the Kotlin compiler run incrementally"
        result.task(":compileKotlin").outcome == TaskOutcome.SUCCESS
        !result.output.contains("Non-incremental compilation will be performed")
        !result.output.contains("require a full rebuild for incremental task ':" + tool + "Kotlin'")
        tool != "ksp" || dirtyFiles() == ["src/main/kotlin/app/BookApi.kt", "src/main/kotlin/app/CountApi.kt", "src/main/kotlin/other/Elsewhere.kt"]

        and: "the module still binds the resolvers of the files that did not change, in another package"
        moduleClass().contains("@query.count")
        moduleClass().contains("@query.books")

        when: "the class is edited again, in an incremental compilation that follows an incremental one"
        elsewhere("hey")
        build("compileKotlin")

        then:
        tool != "ksp" || dirtyFiles() == ["src/main/kotlin/app/BookApi.kt", "src/main/kotlin/app/CountApi.kt", "src/main/kotlin/other/Elsewhere.kt"]
        moduleClass().contains("@query.count")
        moduleClass().contains("@query.books")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, a resolver class added in another package of a #mode module is bound with those that did not change"() {
        given:
        sample(tool)
        if (mode == "code-first") {
            Files.delete(projectDir.resolve("src/main/resources/graphql/schema.graphqls"))
            Path buildFile = projectDir.resolve("build.gradle")
            Files.writeString(buildFile, Files.readString(buildFile) + (tool == "ksp"
                    ? "\nksp { arg('micronaut.graphql.schema.mode', 'code-first') }\n"
                    : "\nkapt { arguments { arg('micronaut.graphql.schema.mode', 'code-first') } }\n"))
        }
        build("compileKotlin")

        when: "the class resolves a field that the schema has, or adds one to a generated schema"
        file("src/main/kotlin/other/ExtraApi.kt", """
            package other

            import app.Book
            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class ExtraApi {
                ${resolver}
            }
            """)
        def result = build("compileKotlin", "--info")
        report(result)
        printLogs()

        then:
        !result.output.contains("require a full rebuild for incremental task ':" + tool + "Kotlin'")
        schemaClass().contains("other.ExtraApi")
        schemaClass().contains("app.BookApi")
        schemaClass().contains("app.CountApi")
        moduleClass().contains("@query.count")
        moduleClass().contains("@query.books")

        where:
        [tool, [mode, resolver]] << [["ksp", "kapt"], [
                ["schema-first", '@Field(type = "Book") open fun title(@Source book: Book): String = book.title'],
                ["code-first", '@Query open fun extra(): Int = 3']]].combinations()
    }

    void "with #tool, a change of the compile classpath alone runs the processor again, and the module still binds both resolvers"() {
        given:
        sample(tool, true)
        build("compileKotlin")

        when: "a class of the library that the module does not use changes its API"
        helper("public static String hello() { return \"hello\"; }")
        def result = build("compileKotlin", "--info")
        report(result)
        printLogs()

        then: "the processor runs again, and no source file of the module changed"
        result.task(":lib:compileJava").outcome == TaskOutcome.SUCCESS
        result.task(":" + tool + "Kotlin").outcome == TaskOutcome.SUCCESS
        tool != "ksp" || dirtySet().contains("CP changes\n  lib.Helper\n")

        and: "KSP processes again the files of the @GraphQLApi classes, from which it generates the module again"
        tool != "ksp" || dirtyFiles() == ["src/main/kotlin/app/BookApi.kt", "src/main/kotlin/app/CountApi.kt"]

        and: "the module is generated again, and binds every resolver"
        moduleClass().contains("@query.count")
        moduleClass().contains("@query.books")
        moduleServices() == ["io.micronaut.graphql.binding.GeneratedGraphQLModule"]

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, a generated schema has the constants of the enums that are used only as type arguments"() {
        given:
        sample(tool)
        delete("src/main/resources/graphql/schema.graphqls")
        Files.writeString(projectDir.resolve("build.gradle"), read("build.gradle") + (tool == "ksp"
                ? "\nksp { arg('micronaut.graphql.schema.mode', 'code-first') }\n"
                : "\nkapt { arguments { arg('micronaut.graphql.schema.mode', 'code-first') } }\n"))
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            enum class Genre { @GraphQLName("FICTION") NOVEL, HISTORY }

            enum class Format { PAPER, AUDIO }

            @io.micronaut.core.annotation.Introspected
            data class Box<T>(val value: T?)

            @GraphQLApi
            open class BookApi {
                @Query
                open fun genres(): List<Genre> = listOf()

                @Query
                open fun format(): Box<Format> = Box(Format.PAPER)
            }
            """)

        when:
        def result = build("compileKotlin")

        then:
        result.task(":compileKotlin").outcome == TaskOutcome.SUCCESS
        outputSchema().contains("enum Genre {\n  FICTION\n  HISTORY\n}")
        outputSchema().contains("enum Format {\n  PAPER\n  AUDIO\n}")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, a generated schema has the elements of lists, for which kapt writes wildcards"() {
        given:
        sample(tool)
        delete("src/main/resources/graphql/schema.graphqls")
        Files.writeString(projectDir.resolve("build.gradle"), read("build.gradle") + (tool == "ksp"
                ? "\nksp { arg('micronaut.graphql.schema.mode', 'code-first') }\n"
                : "\nkapt { arguments { arg('micronaut.graphql.schema.mode', 'code-first') } }\n"))
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            enum class Genre { FICTION, HISTORY }

            @Introspected
            open class Filter(val genres: List<Genre>, val not: List<Filter>?)

            @Introspected
            open class Shelf(val name: String, val genres: MutableList<out Genre>, val former: MutableList<out Genre?>)

            @GraphQLApi
            open class BookApi {
                @Query
                open fun genres(among: List<Genre>, rows: List<List<Genre>>): List<Genre> = among

                @Query
                open fun shelves(filters: List<Filter>): List<Shelf> = listOf()

                @Query
                open suspend fun row(filters: List<Filter>?): List<Shelf>? = null

                @Query
                open fun best(): MutableList<out Shelf>? = null

                @Field
                @Batched
                open fun size(@Source shelves: List<Shelf>): List<Int> = shelves.map { 1 }
            }
            """)

        when:
        def result = build("compileKotlin")

        then:
        result.task(":compileKotlin").outcome == TaskOutcome.SUCCESS
        outputSchema() == """\
            # Generated by Micronaut GraphQL from the @GraphQLApi beans of this module.

            type Query {
              best: [Shelf${mark}]
              count: Int!
              genres(among: [Genre${mark}]!, rows: [[Genre${mark}]${mark}]!): [Genre${mark}]!
              row(filters: [FilterInput${mark}]): [Shelf${mark}]
              shelves(filters: [FilterInput${mark}]!): [Shelf${mark}]!
            }

            input FilterInput {
              genres: [Genre${mark}]!
              not: [FilterInput${mark}]
            }

            enum Genre {
              FICTION
              HISTORY
            }

            type Shelf {
              name: String!
              genres: [Genre${mark}]!
              former: [Genre]!
              size: Int${mark}
            }
            """.stripIndent()

        and:
        tool == "ksp" || read("build/tmp/kapt3/stubs/main/app/BookApi.java").contains("java.util.List<? extends app.Genre> among")

        where: "KSP gives the nullability of a type argument, and kapt none"
        tool   | mark
        "ksp"  | "!"
        "kapt" | ""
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

    void "with #tool, a nullable argument or input field does not bind to a Kotlin type that is not nullable, unless it has a default"() {
        given:
        sample(tool)
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { books(title: String): [Book!]! count(filter: FilterInput): Int! }
            type Book { title: String! }
            input FilterInput { text: String label: String }
            """)
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class BookApi {
                @Query
                open fun books(title: String): List<Book> = listOf()
            }
            """)
        file("src/main/kotlin/app/CountApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @io.micronaut.core.annotation.Introspected
            data class FilterInput(val text: String = "any", val label: String)

            @GraphQLApi
            open class CountApi {
                @Query
                open fun count(filter: FilterInput?): Int = 1
            }
            """)

        when:
        def result = fail("compileKotlin")
        report(result)

        then:
        result.output.contains("The argument Query.books(title) is nullable in the schema, but bound to a java.lang.String that cannot be null")
        !result.output.contains("The input field FilterInput.text is nullable")

        and: "the stubs of kapt do not tell whether a parameter has a default argument"
        result.output.contains("The input field FilterInput.label is nullable") == (tool == "ksp")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, an ignored constructor parameter that is not nullable fails the build, unless #tool tells of its default"() {
        given:
        sample(tool)
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! count(filter: FilterInput): Int! }
            type Book { title: String! }
            input FilterInput { text: String }
            """)
        file("src/main/kotlin/app/CountApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @io.micronaut.core.annotation.Introspected
            data class FilterInput(val text: String?, @GraphQLIgnore val page: Int = 1, @GraphQLIgnore val tenant: String)

            @GraphQLApi
            open class CountApi {
                @Query
                open fun count(filter: FilterInput?): Int = 1
            }
            """)

        when:
        def result = fail("compileKotlin")
        report(result)

        then:
        result.output.contains("The constructor parameter tenant of app.FilterInput is ignored with @GraphQLIgnore, but the input type cannot be built without it")

        and: "the stubs of kapt do not tell whether a parameter has a default argument"
        result.output.contains("The constructor parameter page of app.FilterInput is ignored with @GraphQLIgnore") == (tool == "kapt")
        result.output.contains("A default argument is only seen with KSP") == (tool == "kapt")

        where:
        tool << ["ksp", "kapt"]
    }

    void "with #tool, an access annotation that a resolver method does not inherit from a generic class is found by #task"() {
        given: "a method that Kotlin overrides through a bridge method, which the stubs of kapt do not tell"
        sample(tool)
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! count(of: Int!): Int! }
            type Book { title: String! }
            """)
        file("src/main/kotlin/app/CountApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*
            import jakarta.annotation.security.RolesAllowed

            abstract class Counting<T> {
                @RolesAllowed("ADMIN")
                abstract fun count(of: T): Int
            }

            @GraphQLApi
            open class CountApi : Counting<Int>() {
                @Query
                override fun count(of: Int): Int = of
            }
            """)
        file("src/main/kotlin/app/Application.kt", """
            package app

            fun main() = io.micronaut.context.ApplicationContext.run().close()
            """)
        Path buildFile = projectDir.resolve("build.gradle")
        Files.writeString(buildFile, Files.readString(buildFile) + """
            dependencies {
                implementation ${files("runtime")}
            }
            tasks.register('run', JavaExec) {
                classpath = sourceSets.main.runtimeClasspath
                mainClass = 'app.ApplicationKt'
            }
            """.stripIndent())

        when:
        def result = fail("run")
        report(result)

        then:
        result.tasks(TaskOutcome.FAILED)*.path == [task]
        result.output.contains("The access annotation of app.Counting.count, which the resolver method")
        result.output.contains("does not apply to it, as the annotation is not inherited. Put an access annotation on the resolver method")

        where:
        tool   | task
        "ksp"  | ":kspKotlin"
        "kapt" | ":run"
    }

    void "with #tool, an access annotation of a constructor property that its getter does not have is reported: #reported"() {
        given: "KSP gives the property the annotation, and the stubs of kapt only the parameter of the constructor"
        sample(tool)
        file("src/main/kotlin/app/Book.kt", """
            package app

            @jakarta.annotation.security.RolesAllowed("ADMIN")
            annotation class AdminOnly

            @io.micronaut.core.annotation.Introspected
            data class Book(@AdminOnly val title: String)
            """)

        when:
        def result = reported ? fail("compileKotlin") : build("compileKotlin")
        report(result)

        then:
        result.output.contains("The property title of app.Book has an access annotation that the getter does not have") == reported

        where:
        tool   | reported
        "ksp"  | false
        "kapt" | true
    }

    void "with KSP, the parameters of a Java library compiled without their names cannot name an argument"() {
        given: "a library compiled without -parameters: kapt, unlike KSP, reads the names from its debug information"
        sample("ksp", true)
        file("lib/build.gradle", """
            plugins {
                id 'java-library'
            }
            dependencies {
                compileOnly ${files("compile")}
            }
            """)
        file("lib/src/main/java/lib/Finder.java", """
            package lib;

            public class Finder {
                @io.micronaut.graphql.annotation.Query
                public String find(String title) { return title; }
            }
            """)
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! count: Int! find(title: String): String own(p0: String): String }
            type Book { title: String! }
            """)
        file("src/main/kotlin/app/FinderApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class FinderApi : lib.Finder() {
                @Query
                open fun own(p0: String?): String? = p0
            }
            """)

        when:
        def result = fail("compileKotlin")
        report(result)

        then:
        result.output.contains("Parameter 1 of lib.Finder.find has no name, as its class was compiled without the names of its parameters")

        and: "a parameter of the source can have the name that KSP gives one without a name"
        !result.output.contains("FinderApi.own")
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
        String first = outputSchema()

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
        outputSchema() == first
        moduleClass().contains("@query.count")
        moduleClass().contains("@query.books")

        where:
        tool   | element
        "ksp"  | "Book!"
        "kapt" | "Book"
    }

    void "with #tool, valid @GraphQLError methods compile, and invalid ones fail the build"() {
        given:
        sample(tool)
        errors("""
            @GraphQLError
            open fun single(exception: IllegalStateException): graphql.GraphQLError? = null

            @GraphQLError
            open fun list(exception: IllegalArgumentException, environment: DataFetchingEnvironment, error: graphql.GraphQLError): List<graphql.GraphQLError> = listOf()

            @GraphQLError
            open fun any(exception: UnsupportedOperationException, error: graphql.GraphQLError, environment: DataFetchingEnvironment): List<Any> = listOf()
            """)

        when:
        def result = build("compileKotlin")

        then:
        result.task(":compileKotlin").outcome == TaskOutcome.SUCCESS

        when:
        errors("""
            @GraphQLError
            open fun none(): graphql.GraphQLError? = null

            @GraphQLError
            open fun text(exception: IllegalStateException): String = ""

            @GraphQLError
            open fun texts(exception: IllegalStateException): List<String> = listOf()

            @GraphQLError
            open fun other(exception: IllegalStateException, other: String): graphql.GraphQLError? = null

            @GraphQLError
            open suspend fun later(exception: IllegalStateException): graphql.GraphQLError? = null
            """)
        result = fail("compileKotlin")
        report(result)

        then:
        result.output.contains("The @GraphQLError method app.Errors.none is invalid: its first parameter must be the exception it handles")
        result.output.contains("The @GraphQLError method app.Errors.text is invalid: it must return a graphql.GraphQLError or a list of them")
        result.output.contains("The @GraphQLError method app.Errors.texts is invalid: it must return a graphql.GraphQLError or a list of them, not a collection of java.lang.String")
        result.output.contains("The @GraphQLError method app.Errors.other is invalid: a parameter after the exception can only be the DataFetchingEnvironment or the graphql.GraphQLError")
        result.output.contains("The @GraphQLError method app.Errors.later is invalid: it cannot be a suspend function, as it is called without a coroutine")

        where:
        tool << ["ksp", "kapt"]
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
        String schema = outputSchema()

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

    void "with #tool, a code-first module declares the result of a suspend function as nullable as #tool gives it"() {
        given:
        sample(tool)
        Files.delete(projectDir.resolve("src/main/resources/graphql/schema.graphqls"))
        Path buildFile = projectDir.resolve("build.gradle")
        Files.writeString(buildFile, Files.readString(buildFile) + (tool == "ksp"
                ? "\nksp { arg('micronaut.graphql.schema.mode', 'code-first') }\n"
                : "\nkapt { arguments { arg('micronaut.graphql.schema.mode', 'code-first') } }\n"))
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*
            import org.jspecify.annotations.NullMarked

            @GraphQLApi
            open class BookApi {
                @Query
                open fun book(): Book = Book("a")

                @Query
                open suspend fun later(): Book = Book("a")

                @Query
                open suspend fun maybe(): Book? = null

                @Query
                open suspend fun pages(): Long = 1

                @Query
                open suspend fun maybePages(): Long? = null

                @Query
                @NullMarked
                open suspend fun marked(): Book = Book("a")

                @Query
                @NullMarked
                open suspend fun maybeMarked(): Book? = null
            }
            """)
        annotatedApi()

        when:
        report(build("compileKotlin", "--info"))
        Map<String, String> types = outputSchema().readLines()*.trim()*.split(": ").findAll { it.length == 2 }.collectEntries()

        then: "KSP gives the function as it is declared, and kapt a Java signature that does not tell"
        types.subMap(expected.keySet()) == expected

        where:
        tool << ["ksp", "kapt"]
        expected << [
                [book: "Book!", later: "Book!", maybe: "Book", pages: "Long!", maybePages: "Long", marked: "Book!", maybeMarked: "Book",
                 plain: "Book!", annotated: "Book!", maybeAnnotated: "Book"],
                [book: "Book!", later: "Book", maybe: "Book", pages: "Long", maybePages: "Long", marked: "Book!", maybeMarked: "Book!",
                 plain: "Book!", annotated: "Book", maybeAnnotated: "Book"]
        ]
    }

    void "with KSP, a suspend function whose result is nullable does not resolve a field that is not nullable"() {
        given:
        sample("ksp")
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { later: Book! maybe: Book! plain: Book! annotated: Book! maybeAnnotated: Book! count: Int! }
            type Book { title: String! }
            """)
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class BookApi {
                @Query
                open suspend fun later(): Book = Book("a")

                @Query
                open suspend fun maybe(): Book? = null
            }
            """)
        annotatedApi()

        when:
        def result = fail("compileKotlin")
        report(result)

        then:
        result.output.contains("The field Query.maybe is non-null in the schema, but app.Book is declared nullable")
        !result.output.contains("The field Query.later")

        and: "an annotation of the class is not one of its functions"
        result.output.contains("The field Query.maybeAnnotated is non-null in the schema, but app.Book is declared nullable")
        !result.output.contains("The field Query.annotated")
        !result.output.contains("The field Query.plain")
    }

    void "with #tool, the resolver methods are listed as those of Java, and an incremental compilation lists the same"() {
        given:
        sample(tool)
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { later(id: ID!): Book matrix(pages: [Int!]!): Int count: Int! }
            type Book { title: String author: String part(of: Int): Part }
            type Part { label: String size: Int }
            """)
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*
            import io.micronaut.scheduling.annotation.ExecuteOn
            import io.micronaut.security.annotation.Secured

            @GraphQLApi
            @Secured("isAuthenticated()")
            @ExecuteOn("io")
            open class BookApi {
                @io.micronaut.core.annotation.Introspected
                class Part(val label: String)

                @Query
                open suspend fun later(id: String): Book? = null

                @Query
                @Secured("ADMIN", "\\\${app.editor-role}", "A, \\"B\\"", "É\\n\\u2028")
                open fun matrix(pages: IntArray): Int? = null

                @Field
                @Batched(maxBatchSize = 50)
                open fun author(@Source books: List<Book>): List<String?> = listOf()

                @Field
                open fun part(@Source book: Book, of: Int?): Part? = null

                @Field(type = "Part")
                open fun size(@Source part: Part): Int? = null
            }
            """)
        String expected = '''\
            Book.author = app.BookApi#author(java.util.List) @Batched(50) @Secured["isAuthenticated()"] @ExecuteOn("io")
            Book.part = app.BookApi#part(app.Book, java.lang.Integer) @Secured["isAuthenticated()"] @ExecuteOn("io")
            Part.size = app.BookApi#size(app.BookApi$Part) @Secured["isAuthenticated()"] @ExecuteOn("io")
            Query.count = app.CountApi#count()
            Query.later = app.BookApi#later(java.lang.String) @Secured["isAuthenticated()"] @ExecuteOn("io")
            Query.matrix = app.BookApi#matrix(int[]) @Secured["ADMIN", "${app.editor-role}", "A, \\"B\\"", "É\\n\\u2028"] @ExecuteOn("io")
            '''.stripIndent()

        when:
        report(build("compileKotlin", "--info"))

        then:
        resolvers() == expected

        when:
        unrelated("hi")
        def result = build("compileKotlin", "--info")

        then:
        !result.output.contains("Non-incremental compilation will be performed")
        resolvers() == expected

        where:
        tool << ["ksp", "kapt"]
    }

    void "with KSP, the name of a function that is none of Java is quoted in the list of resolver methods"() {
        given: "kapt leaves such a function out of its stubs"
        sample("ksp")
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { spaced: Int! count: Int! }
            """)
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            open class BookApi {
                @Query("spaced")
                open fun `a = b, c`(): Int = 1
            }
            """)

        when:
        report(build("compileKotlin"))

        then:
        resolvers() == 'Query.count = app.CountApi#count()\nQuery.spaced = app.BookApi#"a = b, c"()\n'
    }

    void "with #tool, an expression that a bean inherits fails the build"() {
        given:
        sample(tool)
        file("src/main/kotlin/app/BookApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*
            import io.micronaut.security.annotation.Secured

            @Secured("#{ 1 == 1 }")
            open class Base

            @GraphQLApi
            open class BookApi : Base() {
                @Query
                open fun books(): List<Book> = listOf()
            }
            """)

        when:
        def result = fail("compileKotlin")

        then:
        result.output.contains("The @Secured rule of a resolver method is an expression, which resolver methods do not support.")

        where:
        tool << ["ksp", "kapt"]
    }

    /**
     * A resolver class whose own annotation is one that marks a result as nullable.
     */
    void annotatedApi() {
        file("src/main/kotlin/app/AnnotatedApi.kt", """
            package app

            import io.micronaut.graphql.annotation.*

            annotation class Nullable

            @Nullable
            @GraphQLApi
            open class AnnotatedApi {
                @Query
                open fun plain(): Book = Book("a")

                @Query
                open suspend fun annotated(): Book = Book("a")

                @Query
                open suspend fun maybeAnnotated(): Book? = null
            }
            """)
    }

    void errors(String methods) {
        file("src/main/kotlin/app/Errors.kt", """
            package app

            import graphql.schema.DataFetchingEnvironment
            import io.micronaut.graphql.annotation.GraphQLError

            @jakarta.inject.Singleton
            open class Errors {
                ${methods}
            }
            """)
    }

    /**
     * @return the services whose entries the processor generated for the module
     */
    List<String> moduleServices() {
        return Files.walk(projectDir.resolve("build"))
                .filter { !it.toString().contains("kspCaches") && Files.isRegularFile(it) }
                .filter { it.parent.fileName.toString().startsWith("io.micronaut.graphql.") }
                .toList()
                .collect { it.parent.fileName.toString() }
                .unique()
                .sort()
    }

    /**
     * @return the files that the last KSP compilation processed, which KSP deems dirty
     */
    List<String> dirtyFiles() {
        String log = dirtySet()
        String dirty = log.substring(log.lastIndexOf("Dirty:\n") + "Dirty:\n".length(), log.lastIndexOf("Dirty / All"))
        return dirty.readLines()*.trim().findAll { !it.isEmpty() }.sort()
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
