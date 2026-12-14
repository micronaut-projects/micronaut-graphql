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

    void "an application that defines a type the library defines fails to compile"() {
        given:
        file("app/src/main/resources/graphql/schema.graphqls", """
            extend type Query { count: Int! }
            type Book { isbn: String }
            """)

        when:
        def result = fail(":app:compileJava")

        then:
        result.output.contains("The GraphQL type Book is defined both by the module of library.LibraryApi, in graphql/schema.graphqls and by this module, in graphql/schema.graphqls")
    }
}
