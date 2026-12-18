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
import spock.lang.PendingFeature

/**
 * A library and an application, both compiled with the processor under Gradle, which each have a
 * {@code graphql/schema.graphqls}.
 */
class MultiModuleSpec extends AbstractSampleSpec {

    void setup() {
        settings("library", "app")
        file("library/build.gradle", javaBuild())
        file("library/src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! }
            type Book { title: String! }
            """)
        file("library/src/main/java/library/Book.java", """
            package library;

            @io.micronaut.core.annotation.Introspected
            public record Book(String title) {}
            """)
        file("library/src/main/java/library/LibraryApi.java", """
            package library;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class LibraryApi {
                @Query
                public java.util.List<Book> books() { return java.util.List.of(new Book("Dune")); }
            }
            """)
        file("app/build.gradle", javaBuild("""
            dependencies {
                implementation project(':library')
                implementation ${files("runtime")}
            }
            tasks.register('printSchema', JavaExec) {
                classpath = sourceSets.main.runtimeClasspath
                mainClass = 'app.Application'
            }
            // the application and the library in one jar, whose duplicate resources are dropped
            tasks.register('singleJar', Jar) {
                archiveFileName = 'single.jar'
                duplicatesStrategy = DuplicatesStrategy.EXCLUDE
                from(sourceSets.main.output)
                from({ zipTree(project(':library').tasks.jar.archiveFile) })
                dependsOn(':library:jar')
            }
            tasks.register('printSchemaFromJar', JavaExec) {
                classpath = files(tasks.singleJar) + ${files("runtime")}
                mainClass = 'app.Application'
            }
            """))
        file("app/src/main/resources/graphql/schema.graphqls", """
            extend type Query { count: Int! }
            """)
        file("app/src/main/java/app/AppApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class AppApi {
                @Query
                public int count() { return 1; }
            }
            """)
        file("app/src/main/java/app/Application.java", """
            package app;

            import graphql.GraphQL;
            import graphql.schema.idl.SchemaPrinter;
            import io.micronaut.context.ApplicationContext;

            public class Application {
                public static void main(String[] args) {
                    try (ApplicationContext context = ApplicationContext.run()) {
                        System.out.println(new SchemaPrinter().print(context.getBean(GraphQL.class).getGraphQLSchema()));
                    }
                }
            }
            """)
    }

    void "the application's schema has the fields of both modules, run from the classes and from a single jar"() {
        when:
        def result = build(":app:printSchema", ":app:printSchemaFromJar")

        then: "the application compiled against the library's schema, and merges both at runtime"
        result.task(":app:compileJava").outcome == TaskOutcome.SUCCESS
        result.output.count("books: [Book!]!") == 2
        result.output.count("count: Int!") == 2
    }

    void "two libraries whose module names differ only in characters that a class name cannot have both reach the application"() {
        given: "a library named books-api and another named books.api"
        settings("library", "authors", "app")
        file("library/build.gradle", javaBuild("""
            tasks.withType(JavaCompile).configureEach {
                options.compilerArgs += '-Amicronaut.graphql.module=books-api'
            }
            """))
        file("authors/build.gradle", javaBuild("""
            dependencies {
                implementation project(':library')
            }
            tasks.withType(JavaCompile).configureEach {
                options.compilerArgs += '-Amicronaut.graphql.module=books.api'
            }
            """))
        file("authors/src/main/resources/graphql/authors.graphqls", """
            extend type Query { authors: [String!]! }
            """)
        file("authors/src/main/java/authors/AuthorsApi.java", """
            package authors;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class AuthorsApi {
                @Query
                public java.util.List<String> authors() { return java.util.List.of("Herbert"); }
            }
            """)
        file("app/build.gradle", read("app/build.gradle").replace("implementation project(':library')",
                "implementation project(':library')\n                implementation project(':authors')"))

        when:
        def result = build(":app:printSchema")

        then: "each library has a module of its own, and the application's schema has the fields of both"
        result.output.contains("books: [Book!]!")
        result.output.contains("authors: [String!]!")
        result.output.contains("count: Int!")
        def modules = { String project ->
            projectDir.resolve(project + "/build/classes/java/main/io/micronaut/graphql/generated").toFile().list().findAll { it.endsWith(".class") }
        }
        // the class that describes the module to its dependents, and the class of its schema
        modules("library").collect { it.substring(0, it.indexOf('_')) }.sort() == ["GraphQLModule", "GraphQLSchema"]
        modules("authors").collect { it.substring(0, it.indexOf('_')) }.sort() == ["GraphQLModule", "GraphQLSchema"]
        modules("library").intersect(modules("authors")).isEmpty()
    }

    void "a field that the library adds reaches the application, which compiles again against it"() {
        given:
        build(":app:compileJava")

        when: "the library adds a field and its resolver"
        libraryCount()
        file("library/src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! total: Int! }
            type Book { title: String! }
            """)
        def result = build(":app:printSchema", "--info")
        report(result)

        then: "the application compiles again, with the library's schema, and has the field"
        result.task(":app:compileJava").outcome == TaskOutcome.SUCCESS
        result.output.contains("total: Int!")
        result.output.contains("count: Int!")
    }

    void "a field that the library adds, which the application defines, fails the application's compilation, the module named by the option: #named"() {
        given:
        if (named) {
            file("library/build.gradle", javaBuild("""
                tasks.withType(JavaCompile).configureEach {
                    options.compilerArgs += '-Amicronaut.graphql.module=library'
                }
                """))
        }
        build(":app:compileJava")

        when: "the library adds the field that the application defines"
        libraryCount()
        file("library/src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! total: Int! }
            type Book { title: String! }
            extend type Query { count: Int! }
            """)
        file("library/src/main/java/library/TotalApi.java", read("library/src/main/java/library/TotalApi.java").replace(
                "public int total() { return 2; }", "public int total() { return 2; }\n    @Query public int count() { return 3; }"))
        def result = fail(":app:compileJava", "--info")
        report(result)

        then: "the application compiles again, though the class that describes the library may keep its name"
        result.output.contains("graphql/schema.graphqls:2:21: The GraphQL field Query.count is defined both by "
                + (named ? "the module library" : "the module of library.LibraryApi")
                + ", in graphql/schema.graphqls:4:21 and by this module, in graphql/schema.graphqls:2:21")

        where:
        named << [false, true]
    }

    @PendingFeature(reason = "Gradle compiles no class of the application again for a class that is new on its classpath, which no class of it refers to: the guide tells to compile from clean")
    void "a library's first module reaches the application"() {
        given: "a library with no resolvers"
        delete("library/src/main/java/library/LibraryApi.java")
        delete("library/src/main/resources/graphql/schema.graphqls")
        file("app/src/main/resources/graphql/schema.graphqls", """
            type Query { count: Int! }
            """)
        build(":app:compileJava")

        when: "the library gets resolvers, and defines the field that the application defines"
        file("library/src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! }
            type Book { title: String! }
            """)
        file("library/src/main/java/library/LibraryApi.java", """
            package library;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class LibraryApi {
                @Query
                public java.util.List<Book> books() { return java.util.List.of(); }
            }
            """)
        def result = fail(":app:compileJava", "--info")
        report(result)

        then:
        result.output.contains("The GraphQL type Query is defined both by")
    }

    /**
     * Adds a resolver of Query.total to the library.
     */
    void libraryCount() {
        file("library/src/main/java/library/TotalApi.java", """
            package library;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class TotalApi {
                @Query
                public int total() { return 2; }
            }
            """)
    }

    void "an application that defines a type the library defines fails to compile"() {
        given:
        file("app/src/main/resources/graphql/schema.graphqls", """
            extend type Query { count: Int! }
            type Book { isbn: String }
            """)

        when:
        def result = fail(":app:compileJava")

        then:
        result.output.contains("graphql/schema.graphqls:3:1: The GraphQL type Book is defined both by the module of library.LibraryApi,"
                + " in graphql/schema.graphqls:3:1 and by this module, in graphql/schema.graphqls:3:1")
    }
}
