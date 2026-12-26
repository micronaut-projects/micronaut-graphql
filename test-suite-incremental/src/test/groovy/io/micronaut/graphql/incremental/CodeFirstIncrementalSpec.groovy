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

/**
 * A code-first Java module, whose schema the processor generates with the descriptions of the
 * Javadoc, compiled again after an edit. Gradle gives the processor the classes that it does not
 * compile again from their class files, which keep no Javadoc.
 */
class CodeFirstIncrementalSpec extends AbstractSampleSpec {

    void setup() {
        settings()
        file("build.gradle", javaBuild())
        file("src/main/java/app/Book.java", """
            package app;

            /**
             * A published book.
             *
             * @param title the title of the book
             */
            @io.micronaut.core.annotation.Introspected
            public record Book(String title) {}
            """)
        file("src/main/java/app/BookApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class BookApi {
                /**
                 * Lists the books.
                 *
                 * @param first the number of books
                 */
                @Query
                public java.util.List<Book> books(Integer first) { return java.util.List.of(); }
            }
            """)
        file("src/main/java/app/Unrelated.java", """
            package app;

            public class Unrelated {
                public String hello() { return "hello"; }
            }
            """)
        file("src/main/java/app/Genre.java", """
            package app;

            /**
             * The genre of a book.
             */
            public enum Genre {
                /** Made up. */
                FICTION,
                /** True. */
                FACT
            }
            """)
        file("src/main/java/app/Library.java", """
            package app;

            public class Library {

                /**
                 * A shelf of the library.
                 */
                @io.micronaut.core.annotation.Introspected
                @io.micronaut.graphql.annotation.GraphQLName("Shelf")
                public static class Shelf {
                    private String name;

                    /**
                     * @return the name of the shelf
                     */
                    public String getName() { return name; }

                    public void setName(String name) { this.name = name; }
                }

                /**
                 * A filter of shelves.
                 */
                @io.micronaut.core.annotation.Introspected
                @io.micronaut.graphql.annotation.GraphQLName("ShelfFilter")
                public static class ShelfFilter {
                    private final java.util.List<String> names;

                    /**
                     * @param names the names of the shelves
                     */
                    public ShelfFilter(java.util.List<String> names) { this.names = names; }

                    public java.util.List<String> getNames() { return names; }
                }
            }
            """)
        file("src/main/java/app/ShelfApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class ShelfApi {
                /**
                 * Finds the shelves.
                 *
                 * @param filter the filter of the shelves
                 */
                @Query
                public java.util.List<Library.Shelf> shelves(Library.ShelfFilter filter) { return java.util.List.of(); }

                /**
                 * Lists the shelves of genres.
                 *
                 * @param genres the genres
                 */
                @Query
                public java.util.List<Library.Shelf> shelvesOf(java.util.List<Genre> genres) { return java.util.List.of(); }

                public java.util.List<Library.Shelf> shelvesOf(Genre genre) { return java.util.List.of(); }
            }
            """)
    }

    void "an edit of a class that is no part of the schema keeps the descriptions of the classes that are not compiled again"() {
        given:
        build("compileJava")
        String full = generatedSchema()

        when:
        file("src/main/java/app/Unrelated.java", "package app; public class Unrelated { public String hello() { return \"hi\"; } }")
        def result = build("compileJava", "--info")
        report(result)

        then:
        isIncremental(result)
        full.contains(DESCRIBED)
        generatedSchema() == full
    }

    void "a comment changed or removed in a source is changed or removed in the schema, and stays so"() {
        given:
        build("compileJava")

        when: "the comment of the record is changed, and its tag removed"
        file("src/main/java/app/Book.java", """
            package app;

            /**
             * A book on the shelf.
             */
            @io.micronaut.core.annotation.Introspected
            public record Book(String title) {}
            """)
        def changed = build("compileJava", "--info")
        report(changed)
        String afterChange = generatedSchema()

        and: "then a class that is no part of the schema is edited"
        file("src/main/java/app/Unrelated.java", "package app; public class Unrelated { public String hello() { return \"hi\"; } }")
        build("compileJava")
        String afterUnrelated = generatedSchema()

        and: "then the comment of the record is removed"
        file("src/main/java/app/Book.java", """
            package app;

            @io.micronaut.core.annotation.Introspected
            public record Book(String title) {}
            """)
        build("compileJava")
        String afterRemoval = generatedSchema()
        boolean bookCommentsKept = exists(COMMENTS + "app.Book.txt")
        file("src/main/java/app/Unrelated.java", "package app; public class Unrelated { public String hello() { return \"hello\"; } }")
        build("compileJava")

        then: "the record is described by its new comment alone, which the comments of the resolver, not compiled again, keep company"
        isIncremental(changed)
        afterChange.contains(QUERY + '''

"A book on the shelf."
type Book {
  title: String
}

''' + OTHER_TYPES)
        !afterChange.contains("A published book")
        !afterChange.contains("the title of the book")
        afterUnrelated == afterChange

        and: "a record with no comment is not described, and keeps no comment for the compilations that read its class file"
        afterRemoval.contains(QUERY + '''

type Book {
  title: String
}

''' + OTHER_TYPES)
        !afterRemoval.contains("A book on the shelf")
        !bookCommentsKept
        generatedSchema() == afterRemoval
        exists(COMMENTS + "app.BookApi.txt")
    }

    void "overloads whose parameters have types of one simple name keep their own descriptions, or none"() {
        given:
        ["a", "b", "c"].each {
            file("src/main/java/app/$it/Filter.java", """
                package app.$it;

                @io.micronaut.core.annotation.Introspected
                @io.micronaut.graphql.annotation.GraphQLName("Filter${it.toUpperCase()}")
                public record Filter(String name) {}
                """)
        }
        file("src/main/java/app/FilterApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class FilterApi {
                /** Finds by the first filter. */
                @Query("first")
                public String find(app.a.Filter filter) { return ""; }

                /** Finds by the second filter. */
                @Query("second")
                public String find(app.b.Filter filter) { return ""; }

                @Query("third")
                public String find(app.c.Filter filter) { return ""; }
            }
            """)
        build("compileJava")
        String full = generatedSchema()

        when:
        file("src/main/java/app/Unrelated.java", "package app; public class Unrelated { public String hello() { return \"hi\"; } }")
        def result = build("compileJava", "--info")
        report(result)

        then:
        isIncremental(result)
        full.contains('''  "Finds by the first filter."
  first(filter: FilterAInput): String
  "Finds by the second filter."
  second(filter: FilterBInput): String
''')
        full.contains("\n  third(filter: FilterCInput): String\n")
        generatedSchema() == full
    }

    /**
     * The directory of the files that keep the comments of the classes of the sample.
     */
    static final String COMMENTS = "build/generated/sources/annotationProcessor/java/main/META-INF/micronaut/graphql/comments/"

    static final String QUERY = '''type Query {
  "Lists the books."
  books(
    "the number of books"
    first: Int
  ): [Book]
  "Finds the shelves."
  shelves(
    "the filter of the shelves"
    filter: ShelfFilterInput
  ): [Shelf]
  "Lists the shelves of genres."
  shelvesOf(
    "the genres"
    genres: [Genre]
  ): [Shelf]
}'''

    static final String OTHER_TYPES = '''"The genre of a book."
enum Genre {
  "Made up."
  FICTION
  "True."
  FACT
}

"A shelf of the library."
type Shelf {
  "the name of the shelf"
  name: String
}

"A filter of shelves."
input ShelfFilterInput {
  "the names of the shelves"
  names: [String]
}'''

    /**
     * The schema of the sample, every element of which its comment describes.
     */
    static final String DESCRIBED = QUERY + '''

"A published book."
type Book {
  "the title of the book"
  title: String
}

''' + OTHER_TYPES

    /**
     * @return the schema that the processor generated for the module
     */
    String generatedSchema() {
        File dir = projectDir.resolve("build/classes/java/main/META-INF/micronaut/graphql/generated").toFile()
        File[] modules = dir.listFiles()
        assert modules != null && modules.length == 1
        return new File(modules[0], "schema.graphqls").text
    }
}
