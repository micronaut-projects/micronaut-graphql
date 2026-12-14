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
 * A code-first library and a code-first application, both compiled with the processor under
 * Gradle, neither of which has SDL files: each generates its schema.
 */
class CodeFirstMultiModuleSpec extends AbstractSampleSpec {

    void setup() {
        settings("library", "app")
        file("library/build.gradle", javaBuild())
        file("library/src/main/java/library/Book.java", """
            package library;

            @io.micronaut.core.annotation.Introspected
            public record Book(@io.micronaut.core.annotation.NonNull String title) {}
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
        file("app/src/main/java/app/AppApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;
            import library.Book;

            @GraphQLApi
            public class AppApi {
                @Query
                public int count() { return 1; }

                @Field
                public int pages(@Source Book book) { return 412; }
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
                        GraphQL graphQL = context.getBean(GraphQL.class);
                        System.out.println(new SchemaPrinter().print(graphQL.getGraphQLSchema()));
                        System.out.println("RESULT " + graphQL.execute("{ count books { title pages } }").toSpecification());
                    }
                }
            }
            """)
    }

    void "the application's generated schema extends the library's, and both reach it, from the classes and from a single jar"() {
        when:
        def result = build(":app:printSchema", ":app:printSchemaFromJar")

        then: "the application declares only its own fields, and extends the library's types"
        result.task(":app:compileJava").outcome == TaskOutcome.SUCCESS
        String generated = generatedSchema("app")
        generated.contains("extend type Query")
        generated.contains("count: Int!")
        generated.contains("extend type Book")
        !(generated =~ /(?m)^type Book \{/).find()
        (generatedSchema("library") =~ /(?m)^type Book \{/).find()

        and: "the runtime merges both schemas"
        result.output.count("books: [Book]") == 2
        result.output.count("count: Int!") == 2
        result.output.count("RESULT {data={count=1, books=[{title=Dune, pages=412}]}}") == 2
    }

    void "an application that defines a root field of the library fails to compile"() {
        given:
        file("app/src/main/java/app/AppApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class AppApi {
                @Query
                public int count() { return 1; }

                @Query
                public java.util.List<library.Book> books() { return java.util.List.of(); }
            }
            """)

        when:
        def result = fail(":app:compileJava")

        then:
        result.output.contains("The field Query.books is already resolved by a resolver method of a dependency")
    }

    /**
     * @return the schema that the processor generated for a module of the sample
     */
    String generatedSchema(String module) {
        File dir = projectDir.resolve(module + "/build/classes/java/main/META-INF/micronaut/graphql/generated").toFile()
        File[] modules = dir.listFiles()
        assert modules != null && modules.length == 1
        return new File(modules[0], "schema.graphqls").text
    }
}
