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
 * A Java module compiled with the processor under Gradle, compiled again after an edit.
 */
class JavaIncrementalSpec extends AbstractSampleSpec {

    void setup() {
        settings()
        file("build.gradle", javaBuild())
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! count: Int! }
            type Book { title: String! }
            """)
        file("src/main/java/app/Book.java", """
            package app;

            @io.micronaut.core.annotation.Introspected
            public record Book(String title) {}
            """)
        file("src/main/java/app/BookApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class BookApi {
                @Query
                public java.util.List<Book> books() { return java.util.List.of(); }
            }
            """)
        file("src/main/java/app/CountApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class CountApi {
                @Query
                public int count() { return 1; }
            }
            """)
        file("src/main/java/app/Unrelated.java", """
            package app;

            public class Unrelated {
                public String hello() { return "hello"; }
            }
            """)
    }

    void "#description compiles incrementally, and #outcome"() {
        given:
        build("compileJava")

        when:
        edit.call(this)
        def result = expectFailure ? fail("compileJava", "--info") : build("compileJava", "--info")
        report(result)

        then: "the compilation is incremental, unless the schema changed: the schema directory is an input, a change to which Gradle recompiles the whole module for"
        incremental ? isIncremental(result) : result.output.contains("Input property 'graphqlSchema'") && result.output.contains("The input changes require a full rebuild")
        result.output.contains(message)
        !result.output.contains("resolves the field Query.books")
        expectFailure || moduleClass().contains("@query.books")
        expectFailure || schemaClass().contains("app.BookApi") && schemaClass().contains("app.CountApi")

        where:
        description                               | incremental | expectFailure | outcome                         | message                                                                                    | edit
        "an edit of a class that is no resolver"  | true        | false         | "the module still binds both"     | "Incremental compilation of"                                                               | { AbstractSampleSpec spec -> spec.file("src/main/java/app/Unrelated.java", "package app; public class Unrelated { public String hello() { return \"hi\"; } }") }
        "a resolver removed"                      | true        | true          | "the build fails"                 | "No resolver method resolves the field Query.count"                                        | { AbstractSampleSpec spec -> spec.file("src/main/java/app/CountApi.java", "package app; @io.micronaut.graphql.annotation.GraphQLApi public class CountApi {}") }
        "a @GraphQLApi class deleted"             | true        | true          | "the build fails"                 | "No resolver method resolves the field Query.count"                                        | { AbstractSampleSpec spec -> spec.delete("src/main/java/app/CountApi.java") }
        "a property removed from a returned type" | true        | true          | "the build fails"                 | "No resolver method or property resolves the field Book.title: app.Book has no property title" | { AbstractSampleSpec spec -> spec.file("src/main/java/app/Book.java", "package app; @io.micronaut.core.annotation.Introspected public record Book(String name) {}") }
        "a resolver added for a new SDL field"    | false       | false         | "the module binds it"             | "BUILD SUCCESSFUL"                                                                         | { AbstractSampleSpec spec -> spec.addTotal() }
        "an SDL field renamed"                    | false       | true          | "the build fails"                 | "The schema has no field Query.count"                                                      | { AbstractSampleSpec spec -> spec.file("src/main/resources/graphql/schema.graphqls", "type Query { books: [Book!]! total: Int! }\ntype Book { title: String! }") }
    }

    void "an access annotation of a record component that the accessor does not have fails the build"() {
        given:
        file("src/main/java/app/Book.java", """
            package app;

            import jakarta.annotation.security.*;

            @io.micronaut.core.annotation.Introspected
            public record Book(@RolesAllowed("ADMIN") String title) {
                public String title() { return title.trim(); }
            }
            """)

        when:
        def result = fail("compileJava")

        then: "the processor reads the source of the record from the compiler that Gradle runs"
        result.output.contains("The component title of app.Book has an access annotation that the accessor does not have")
    }

    void "an incremental compilation lists the resolver methods of the classes that it does not compile again as the first one did"() {
        given:
        file("src/main/java/app/BookApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            @io.micronaut.security.annotation.Secured("ADMIN")
            public class BookApi {
                @Query
                @io.micronaut.scheduling.annotation.ExecuteOn("io")
                public java.util.List<Book> books() { return java.util.List.of(); }
            }
            """)
        build("compileJava")

        expect:
        resolvers() == 'Query.books = app.BookApi#books() @Secured["ADMIN"] @ExecuteOn("io")\nQuery.count = app.CountApi#count()\n'

        when:
        file("src/main/java/app/CountApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class CountApi {
                @Query
                @jakarta.annotation.security.RolesAllowed("USER")
                public int count() { return 1; }
            }
            """)
        def result = build("compileJava", "--info")

        then:
        isIncremental(result)
        resolvers() == 'Query.books = app.BookApi#books() @Secured["ADMIN"] @ExecuteOn("io")\nQuery.count = app.CountApi#count() @RolesAllowed["USER"]\n'

        when: "the last resolvers are removed"
        delete("src/main/java/app/BookApi.java")
        delete("src/main/java/app/CountApi.java")
        build("compileJava")

        then:
        !generatedOutputs().any { it.endsWith("/resolvers.txt") }
    }

    void "a new SDL field and its resolver are bound"() {
        given:
        build("compileJava")

        when:
        addTotal()
        build("compileJava")

        then: "the module binds them, and its generated class builds the new field and lists the new resolver method"
        moduleClass().contains("@query.total")
        schemaClass().contains("total")
        schemaClass().contains("app.CountApi")
    }

    void "an SDL file and its resolver removed leave no output of the module as it was"() {
        given:
        addExtra("java")
        build("compileJava")
        String before = moduleId()

        expect:
        schemaClass().contains("graphql/extra.graphqls")
        schemaClass().contains("app.ExtraApi")

        when:
        delete("src/main/resources/graphql/extra.graphqls")
        delete("src/main/java/app/ExtraApi.java")
        build("compileJava")

        then:
        assertExtraRemoved(before)
        !schemaClass().contains("extra")
        !schemaClass().contains("ExtraApi")
        !moduleClass().contains("extra")
    }

    /**
     * @return the constants of the class that the processor generated for the module
     */
    String moduleClass() {
        return generatedClass("GraphQLModule_")
    }

    /**
     * @return the constants of the class that the processor generated for the definitions and
     * the resolver methods of the module
     */
    String schemaClass() {
        return generatedClass("GraphQLSchema_")
    }

    private String generatedClass(String prefix) {
        File dir = projectDir.resolve("build/classes/java/main/io/micronaut/graphql/generated").toFile()
        File[] classes = dir.listFiles({ File file -> file.name.startsWith(prefix) } as FileFilter)
        assert classes != null && classes.length == 1
        return new String(classes[0].bytes, "ISO-8859-1")
    }
}
