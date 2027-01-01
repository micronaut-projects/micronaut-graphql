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
package io.micronaut.graphql.processor

import graphql.language.AstPrinter
import graphql.language.Document
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLModule
import io.micronaut.graphql.binding.GeneratedGraphQLModule
import io.micronaut.inject.BeanDefinition
import spock.lang.TempDir

import javax.annotation.processing.AbstractProcessor
import javax.annotation.processing.Processor
import javax.annotation.processing.RoundEnvironment
import javax.annotation.processing.SupportedAnnotationTypes
import javax.lang.model.SourceVersion
import javax.lang.model.element.TypeElement
import javax.tools.Diagnostic
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

class GraphQLApiVisitorSpec extends AbstractTypeElementSpec {

    /**
     * The parser of the last compilation, whose diagnostics hold its warnings.
     */
    JavaParser lastParser

    static final String TITLE = 'public String getTitle() { return null; }'

    static final String SCHEMA = '''
        type Query {
            books(first: Int): [Book!]!
            book(id: ID!): Book
        }
        type Mutation {
            addBook(input: BookInput!): Book!
        }
        type Book {
            id: ID!
            title: String!
            genre: Genre!
            author: String!
        }
        enum Genre { FICTION HISTORY }
        input BookInput { title: String! genre: Genre! }
        '''

    static final String TYPES = '''
        package test;

        import io.micronaut.core.annotation.Introspected;
        import org.jspecify.annotations.Nullable;

        enum Genre { FICTION, HISTORY }

        @Introspected
        record Book(String id, String title, Genre genre) {}

        @Introspected
        record BookInput(String title, Genre genre) {}

        enum Kind { @io.micronaut.graphql.annotation.GraphQLName("FICTION") NOVEL, HISTORY }

        @Introspected
        @io.micronaut.graphql.annotation.GraphQLName("BookInput")
        record KindInput(String title, Kind genre) {}

        @Introspected
        @io.micronaut.graphql.annotation.GraphQLName("BookInput")
        record LimitedInput(String title, Genre genre, @io.micronaut.graphql.annotation.GraphQLIgnore int limit) {}

        @Introspected
        @io.micronaut.graphql.annotation.GraphQLName("BookInput")
        @org.jspecify.annotations.NullMarked
        record TitleInput(String title, Genre genre) {}

        @Introspected
        @io.micronaut.graphql.annotation.GraphQLName("BookInput")
        class NoteInput {
            private String title;
            private Genre genre;
            public String getTitle() { return title; }
            public void setTitle(String title) { this.title = title; }
            public Genre getGenre() { return genre; }
            @io.micronaut.graphql.annotation.GraphQLIgnore
            public void setGenre(Genre genre) { this.genre = genre; }
        }
        '''

    static final String RESOLVERS = '''
        @Query
        java.util.List<Book> books(@Nullable Integer first) { return java.util.List.of(); }

        @Query
        @Nullable Book book(String id) { return null; }

        @Mutation
        Book addBook(BookInput input) { return null; }

        @Field
        String author(@Source Book book) { return "x"; }
        '''

    @TempDir
    Path schemaDir

    @TempDir
    Path libraryDir

    List<Processor> extraProcessors = []

    /**
     * The directories the compilations have on their classpath, besides that of the test.
     */
    List<Path> classpath = []

    /**
     * The annotation processor options of the compilation.
     */
    Map<String, String> options = [:]

    void setup() {
        options[GraphQLApiVisitor.SCHEMA_DIR_OPTION] = schemaDir.toString()
    }

    void "resolvers that match the schema compile, and a field method records its type"() {
        given:
        schema(SCHEMA)

        when:
        BeanDefinition<?> definition = build(RESOLVERS)

        then:
        definition.getExecutableMethods().find { it.methodName == "author" }.stringValue(Field, "type").get() == "Book"
        definition.getExecutableMethods().size() == 4
    }

    void "a schema file must give an input field with @Bindable(defaultValue) the same default value: #description"() {
        given:
        schema('''
            type Query { search(search: SearchInput): String }
            input SearchInput {
                title: String''' + declared + '''
                limit: Int = 10
                genre: Genre = SCIENCE_FICTION
                since: ''' + date + ''' = "2020-01-31"
            }
            enum Genre { FICTION SCIENCE_FICTION }
            scalar ''' + date)

        when:
        Exception failure = null
        try {
            buildBeanDefinition('test.Api', '''
                package test;

                import io.micronaut.core.annotation.Introspected;
                import io.micronaut.core.bind.annotation.Bindable;
                import io.micronaut.graphql.annotation.*;
                import java.time.LocalDate;

                enum Genre { FICTION, @GraphQLName("SCIENCE_FICTION") SCIFI }

                @Introspected
                record Search(@Bindable(defaultValue = "Dune") String title, @Bindable(defaultValue = "10") int limit,
                              @Bindable(defaultValue = "SCIFI") Genre genre, @Bindable(defaultValue = "2020-01-31") LocalDate since) {}

                @GraphQLApi
                class Api {
                    @Query
                    String search(Search search) { return ""; }
                }
                ''')
        } catch (RuntimeException e) {
            failure = e
        }

        then:
        if (message == null) {
            assert failure == null
        } else {
            assert failure != null
            assert failure.message.contains(message)
        }

        where:
        description        | date        | declared      | message
        "the same default" | 'Date'      | ' = "Dune"'   | null
        "a renamed scalar" | 'LocalDate' | ' = "Dune"'   | null
        "another default"  | 'Date'      | ' = "Other"'  | 'The input field SearchInput.title has the default value "Other" in the schema, but the @Bindable of title gives it "Dune"'
        "no default"       | 'Date'      | ''            | 'The input field SearchInput.title has no default value in the schema, but the @Bindable of title gives it "Dune"'
    }

    void "the property each field is read from is indexed for each class of its type, but for a field a resolver resolves"() {
        given:
        schema('''
            type Query { paint: Paint otherPaint: Paint }
            type Paint { shade: String tone: String name: String }
            ''')

        when:
        List<String> index = moduleIndex("field", '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Paint(@GraphQLName("shade") String color, @GraphQLName("tone") String tint, String name) {}

            @Introspected
            @GraphQLName("Paint")
            record OtherPaint(String shade, @GraphQLName("tone") String tint, String name) {}

            @GraphQLApi
            class Api {
                @Query
                Paint paint() { return null; }

                @Query
                OtherPaint otherPaint() { return null; }

                @Field
                String name(@Source Paint paint) { return ""; }
            }
            ''')

        then:
        index == ["test.Paint#shade=color", "test.Paint#tone=tint", "test.OtherPaint#shade=shade", "test.OtherPaint#tone=tint"]
    }

    void "an input field bound only to a property that a constructor parameter of the same Java name sets fails the build"() {
        given:
        schema('''
            type Query { version: String }
            type Mutation { mix(paint: PaintInput!, mixed: MixedInput!): String }
            input PaintInput { shade: String finish: String }
            input MixedInput { shade: String gloss: String }
            ''')

        when:
        List<String> index = moduleIndex("input", '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            @GraphQLName("PaintInput")
            record Paint(@GraphQLName("shade") String color, String finish) {}

            @Introspected
            @GraphQLName("MixedInput")
            class Mixed {
                private String color;
                Mixed(@GraphQLName("shade") String color) { this.color = color; }
                public String getColor() { return color; }
                @GraphQLName("gloss")
                public void setColor(String color) { this.color = color; }
            }

            @GraphQLApi
            class Api {
                @Query
                String version() { return ""; }

                @Mutation
                String mix(Paint paint, Mixed mixed) { return ""; }
            }
            ''')

        then: "not the property that the runtime never sets, as a constructor parameter has its name"
        def e = thrown(RuntimeException)
        e.message.contains("The input type MixedInput has the field gloss, but test.Mixed has no constructor parameter or writable"
                + " property named gloss")
    }

    void "the constructor parameter or property each input field sets is indexed for each class it builds"() {
        given:
        schema('''
            type Query { version: String }
            type Mutation { mix(paint: PaintInput!): String }
            input PaintInput { shade: String finish: String }
            ''')

        when:
        List<String> index = moduleIndex("input", '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            @GraphQLName("PaintInput")
            record Paint(@GraphQLName("shade") String color, String finish) {}

            @GraphQLApi
            class Api {
                @Query
                String version() { return ""; }

                @Mutation
                String mix(Paint paint) { return ""; }
            }
            ''')

        then:
        index == ["PaintInput|test.Paint#shade=color", "PaintInput|test.Paint#finish=finish"]
    }

    void "one Java input class mapped to two GraphQL input types indexes each input type separately"() {
        given:
        schema('''
            type Query { version: String }
            type Mutation {
                first(filter: FirstInput!): String
                second(filter: SecondInput!): String
            }
            input FirstInput { shade: String }
            input SecondInput { shade: String }
            ''')

        when:
        List<String> index = moduleIndex("input", '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Filter(@GraphQLName("shade") String color) {}

            @GraphQLApi
            class Api {
                @Query
                String version() { return ""; }

                @Mutation
                String first(Filter filter) { return ""; }

                @Mutation
                String second(Filter filter) { return ""; }
            }
            ''')

        then:
        index == ["FirstInput|test.Filter#shade=color", "SecondInput|test.Filter#shade=color"]
    }

    void "#description fails the build"() {
        given:
        schema(sdl)

        when:
        build(resolvers)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                        | sdl                                                     | resolvers                                                        | message
        "a field missing from the schema"  | SCHEMA                                                  | RESOLVERS + '@Query String bookz() { return ""; }'               | "The schema has no field Query.bookz for Api.bookz to resolve"
        "an argument missing"              | SCHEMA                                                  | RESOLVERS.replace("String id", "String isbn")                    | "The field Query.book has no argument isbn. Its arguments are id"
        "a nullable result"                | SCHEMA                                                  | RESOLVERS.replace("Book addBook", "@Nullable Book addBook")      | "The field Mutation.addBook is non-null in the schema, but test.Book is declared nullable"
        "a nullable result of a stage"     | SCHEMA                                                  | RESOLVERS.replace("Book addBook", "java.util.concurrent.CompletionStage<@Nullable Book> addBook") | "The field Mutation.addBook is non-null in the schema, but test.Book is declared nullable"
        "a nullable value of a mapped batch" | SCHEMA                                                | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', '@Batched java.util.Map<Book, @Nullable String> author(@Source java.util.List<Book> books) { return null; }') | "The field Book.author is non-null in the schema, but java.lang.String is declared nullable"
        "a nullable value of a positional batch" | SCHEMA                                            | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', '@Batched java.util.List<@Nullable String> author(@Source java.util.List<Book> books) { return null; }') | "The field Book.author is non-null in the schema, but java.lang.String is declared nullable"
        "a list mismatch"                  | SCHEMA                                                  | RESOLVERS.replace("java.util.List<Book> books", "Book books")    | "The field Query.books is a list in the schema, but test.Book is not a collection"
        "a primitive nullable argument"    | SCHEMA                                                  | RESOLVERS.replace("@Nullable Integer first", "int first")        | "The argument Query.books(first) is nullable in the schema, but bound to the primitive type int"
        "a primitive argument, null default" | SCHEMA.replace("books(first: Int)", "books(first: Int = null)") | RESOLVERS.replace("@Nullable Integer first", "int first") | "The argument Query.books(first) is nullable in the schema, but bound to the primitive type int"
        "a field with no resolver"         | SCHEMA.replace("author: String!", "author: String!\n isbn: String!") | RESOLVERS                                       | "No resolver method or property resolves the field Book.isbn: test.Book has no property isbn"
        "a root field with no resolver"    | SCHEMA.replace("book(id: ID!): Book", "book(id: ID!): Book\n count: Int!") | RESOLVERS                                 | "No resolver method resolves the field Query.count. Add a @Query method named count"
        "a scalar mismatch"                | SCHEMA.replace("title: String!\n            genre", "title: Int!\n            genre") | RESOLVERS                          | "The field Book.title has the type Int in the schema, which java.lang.String does not map to"
        "a schema enum value missing"      | SCHEMA.replace("FICTION HISTORY", "FICTION HISTORY POETRY") | RESOLVERS                                                    | "The enum Genre has the value POETRY, which test.Genre has no constant for"
        "a Java enum constant missing"     | SCHEMA.replace("FICTION HISTORY", "FICTION")            | RESOLVERS                                                        | "The constant HISTORY of test.Genre is not a value of the enum Genre"
        "an input field missing"           | SCHEMA.replace("genre: Genre! }", "genre: Genre! isbn: String }") | RESOLVERS                                              | "The input type BookInput has the field isbn, but test.BookInput has no constructor parameter or writable property named isbn"
        "an invalid schema"                | SCHEMA + "type Broken { field: Missing }"               | RESOLVERS                                                        | "The GraphQL schema is invalid"
        "a nullable list element"          | SCHEMA                                                  | RESOLVERS.replace("java.util.List<Book> books", "java.util.List<@Nullable Book> books") | "The field Query.books element is non-null in the schema, but test.Book is declared nullable"
        "a list for a built-in scalar"     | SCHEMA                                                  | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', 'java.util.List<String> author(@Source Book book) { return null; }') | "The field Book.author is not a list in the schema, but java.util.List is a collection"
        "a list argument for a built-in scalar" | SCHEMA                                             | RESOLVERS.replace("@Nullable Integer first", "java.util.@Nullable List<Integer> first") | "The argument Query.books(first) is not a list in the schema, but java.util.List is a collection"
        "an enum bound twice, mismatched"  | SCHEMA.replace("input BookInput { title: String! genre: Genre! }", "input BookInput { title: String! genre: Kind! } enum Kind { FICTION }") | RESOLVERS | "The constant HISTORY of test.Genre is not a value of the enum Kind"
        "a mutation with no mutation root" | "schema { query: Query }\n" + SCHEMA.replace("type Mutation", "type Changes") | RESOLVERS                    | "The schema has no mutation type for Api.addBook to resolve a field of"
        "a field a dependency resolves"    | SCHEMA.replace("book(id: ID!): Book", "book(id: ID!): Book\n libraryBook: Book") | RESOLVERS + '@Query @Nullable Book libraryBook() { return null; }' | "The field Query.libraryBook is already resolved by a resolver method of a dependency"
        "two Java enums for one value"     | SCHEMA                                                  | RESOLVERS.replace("Book addBook(BookInput input)", "Book addBook(KindInput input)") | "Java enums bound to the same schema enum must use the same constant name for each value"
        "an ignored primitive input parameter" | SCHEMA                                              | RESOLVERS.replace("Book addBook(BookInput input)", "Book addBook(LimitedInput input)") | "The constructor parameter limit of test.LimitedInput is ignored with @GraphQLIgnore, but the input type cannot be built without it"
        "an input field of an ignored property" | SCHEMA                                             | RESOLVERS.replace("Book addBook(BookInput input)", "Book addBook(NoteInput input)") | "The input type BookInput has the field genre, but test.NoteInput has no constructor parameter or writable property named genre"
        "a @Secured expression"            | SCHEMA                                                  | RESOLVERS.replace("@Query\n        @Nullable Book book", "@Query\n        @io.micronaut.security.annotation.Secured(\"#{ 1 == 1 }\")\n        @Nullable Book book") | "The @Secured rule of a resolver method is an expression, which resolver methods do not support"
        "@RolesAllowed with a @Secured rule" | SCHEMA                                                | RESOLVERS.replace("@Query\n        @Nullable Book book", "@Query\n        @io.micronaut.security.annotation.Secured(\"ADMIN\")\n        @jakarta.annotation.security.RolesAllowed(\"USER\")\n        @Nullable Book book") | "has both @RolesAllowed and @Secured with rules of its own"
        "a default value with a schema file" | SCHEMA                                                | RESOLVERS.replace("@Nullable Book book(String id)", "@Nullable Book book(@io.micronaut.graphql.annotation.Argument(defaultValue = \"1\") String id)") | "A default value of @Argument applies to a generated schema"
        "@RolesAllowed with a narrower @Secured" | SCHEMA                                            | RESOLVERS.replace("@Query\n        @Nullable Book book", "@Query\n        @io.micronaut.security.annotation.Secured(\"ADMIN\")\n        @jakarta.annotation.security.RolesAllowed({\"USER\", \"ADMIN\"})\n        @Nullable Book book") | "has both @RolesAllowed and @Secured with rules of its own"
        "a narrower @Secured, after"       | SCHEMA                                                  | RESOLVERS.replace("@Query\n        @Nullable Book book", "@Query\n        @jakarta.annotation.security.RolesAllowed({\"USER\", \"ADMIN\"})\n        @io.micronaut.security.annotation.Secured(\"ADMIN\")\n        @Nullable Book book") | "has both @RolesAllowed and @Secured with rules of its own"
        "a plain Future"                   | SCHEMA.replace("book(id: ID!): Book", "book(id: ID!): Book\n name: String") | RESOLVERS + '@Query java.util.concurrent.Future<String> name() { return null; }' | "A resolver method cannot return a Future that is not a CompletionStage"
        "a class for a String" | SCHEMA | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', 'BookInput author(@Source Book book) { return null; }') | "The field Book.author has the type String in the schema, which test.BookInput does not map to. Use a String, or map the class to the scalar with @GraphQLScalar(\"String\")"
        "an interface for a String" | SCHEMA | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', 'Comparable<String> author(@Source Book book) { return null; }') | "The field Book.author has the type String in the schema, which java.lang.Comparable does not map to"
        "a class for an ID argument" | SCHEMA | RESOLVERS.replace("String id", "BookInput id") | "The argument Query.book(id) has the type ID in the schema, which test.BookInput does not map to"
        "a file for an ID argument" | SCHEMA | RESOLVERS.replace("String id", "io.micronaut.http.multipart.CompletedFileUpload id") | "The argument Query.book(id) has the type ID in the schema, which io.micronaut.http.multipart.CompletedFileUpload does not map to"
        "a boolean for a Date" | SCHEMA.replace("author: String!", "author: Date!") + "scalar Date" | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', 'boolean author(@Source Book book) { return true; }') | "The field Book.author has the type Date in the schema, which boolean does not map to"
        "a date for a Long" | SCHEMA.replace("author: String!", "author: Long!") + "scalar Long" | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', 'java.time.LocalDate author(@Source Book book) { return null; }') | "The field Book.author has the type Long in the schema, which java.time.LocalDate does not map to"
        "an argument no parameter takes" | SCHEMA.replace("books(first: Int)", "books(first: Int, genre: Genre)") | RESOLVERS | "The field Query.books has the argument genre, which no parameter of Api.books takes. Add a parameter for it, or a DataFetchingEnvironment to read it from"
        "an argument of a batched field" | SCHEMA.replace("author: String!", "author(upper: Boolean): String!") | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', '@Batched java.util.List<String> author(@Source java.util.List<Book> books) { return null; }') | "The field Book.author has the argument upper, which the @Batched method Api.author cannot take. Resolve the field with a @Field method that is not @Batched"
        "a class that is a map of a batch"  | SCHEMA.replace("author: String!", "author: Int!") | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', '@Batched Titles author(@Source java.util.List<Book> books) { return null; }\n static class Titles extends java.util.HashMap<Book, String> {}') | "The field Book.author has the type Int in the schema, which java.lang.String does not map to"
        "an argument of a property's field" | SCHEMA.replace("title: String!\n            genre", "title(upper: Boolean): String!\n            genre") | RESOLVERS | "The field Book.title has the argument upper, but is read from the property title of test.Book, which takes no argument. Resolve the field with a @Field method that has a parameter for it"
        "a non-null nullable argument" | SCHEMA | RESOLVERS.replace("@Nullable Integer first", "@org.jspecify.annotations.NonNull Integer first") | "The argument Query.books(first) is nullable in the schema, but bound to a java.lang.Integer that cannot be null. Make it nullable, or make the schema type non-null or give it a default value"
        "a non-null nullable list element" | SCHEMA.replace("books(first: Int)", "books(first: [Int])") | RESOLVERS.replace("@Nullable Integer first", "java.util.@Nullable List<@org.jspecify.annotations.NonNull Integer> first") | "The argument Query.books(first) element is nullable in the schema, but bound to a java.lang.Integer that cannot be null"
        "a non-null nullable input field" | SCHEMA.replace("title: String! genre: Genre! }", "title: String genre: Genre! }") | RESOLVERS.replace("Book addBook(BookInput input)", "Book addBook(TitleInput input)") | "The input field BookInput.title is nullable in the schema, but bound to a java.lang.String that cannot be null"
    }

    void "a field that the resolver methods of two dependencies resolve fails the compilation that supplies its SDL, naming both"() {
        given: "two libraries that both resolve Query.shelf, one as a root field"
        schema(SCHEMA.replace("book(id: ID!): Book", "book(id: ID!): Book\n shelf: Book"))
        classpath << library("ShelfA", '@GraphQLModule(name = "the module shelf-a", bindings = {"@query.shelf"})')
        classpath << library("ShelfB", '@GraphQLModule(name = "the module shelf-b", bindings = {"@query.shelf"})')

        when:
        build(RESOLVERS)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The field Query.shelf is resolved by resolver methods of the module shelf-a and of the module shelf-b")
    }

    void "an error about #description names the SDL file, line and column of the definition"() {
        given: "the SDL file, whose path relative to the classpath root is graphql/schema.graphqls"
        schema(sdl)

        when:
        build(resolvers)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                       | sdl                                                                              | resolvers                                                   | message
        "a field missing from a type"     | SCHEMA                                                                           | RESOLVERS + '@Query String bookz() { return ""; }'          | "graphql/schema.graphqls:2:9: The schema has no field Query.bookz for Api.bookz to resolve"
        "an argument missing"             | SCHEMA                                                                           | RESOLVERS.replace("String id", "String isbn")               | "graphql/schema.graphqls:4:13: The field Query.book has no argument isbn. Its arguments are id"
        "an argument's type"              | SCHEMA                                                                           | RESOLVERS.replace("@Nullable Integer first", "int first")   | "graphql/schema.graphqls:3:19: The argument Query.books(first) is nullable in the schema, but bound to the primitive type int"
        "a field's type"                  | SCHEMA                                                                           | RESOLVERS.replace("Book addBook", "@Nullable Book addBook") | "graphql/schema.graphqls:7:13: The field Mutation.addBook is non-null in the schema, but test.Book is declared nullable"
        "a property's type"               | SCHEMA.replace("title: String!\n            genre", "title: Int!\n            genre") | RESOLVERS                                       | "graphql/schema.graphqls:11:13: The field Book.title has the type Int in the schema, which java.lang.String does not map to"
        "a field no property resolves"    | SCHEMA.replace("author: String!", "author: String!\n isbn: String!")             | RESOLVERS                                                   | "graphql/schema.graphqls:14:2: No resolver method or property resolves the field Book.isbn"
        "a root field with no resolver"   | SCHEMA.replace("book(id: ID!): Book", "book(id: ID!): Book\n count: Int!")       | RESOLVERS                                                   | "graphql/schema.graphqls:5:2: No resolver method resolves the field Query.count"
        "an enum value with no constant"  | SCHEMA.replace("FICTION HISTORY", "FICTION HISTORY POETRY")                      | RESOLVERS                                                   | "graphql/schema.graphqls:15:38: The enum Genre has the value POETRY, which test.Genre has no constant for"
        "a constant not in the enum"      | SCHEMA.replace("FICTION HISTORY", "FICTION")                                     | RESOLVERS                                                   | "graphql/schema.graphqls:15:9: The constant HISTORY of test.Genre is not a value of the enum Genre"
        "an input field"                  | SCHEMA.replace("genre: Genre! }", "genre: Genre! isbn: String }")                | RESOLVERS                                                   | "graphql/schema.graphqls:16:56: The input type BookInput has the field isbn"
        "an invalid schema"               | SCHEMA + "type Broken { field: Missing }"                                        | RESOLVERS                                                   | "graphql/schema.graphqls:17:9: The GraphQL schema is invalid: The field type 'Missing' is not present when resolving type 'Broken'"
        "an SDL file that does not parse" | SCHEMA + "type Broken { field( }"                                                | RESOLVERS                                                   | "graphql/schema.graphqls:17:30: The GraphQL schema file graphql/schema.graphqls is invalid: Invalid syntax"
    }

    void "an error about the SDL alone is reported on no Java element, and one about a resolver on the resolver"() {
        given:
        schema(SCHEMA.replace("book(id: ID!): Book", "book(id: ID!): Book\n count: Int!"))

        when:
        build(RESOLVERS.replace("String id", "String isbn"))

        then: "the root field that no method resolves is reported with its SDL location alone"
        def e = thrown(RuntimeException)
        e.message.contains("error: graphql/schema.graphqls:5:2: No resolver method resolves the field Query.count")
        !(e.message =~ /Api\.java:\d+: error: graphql\/schema\.graphqls:5:2:/)

        and: "the argument that the field does not have, on the parameter, with the SDL location of the field"
        e.message =~ /Api\.java:\d+: error: graphql\/schema\.graphqls:4:13: The field Query\.book has no argument isbn/
    }

    void "an inherited method whose overload takes a class of the same simple name is checked on its own"() {
        given:
        schema("type Query { first(filter: Filter): String second(filter: Filter): String } input Filter { text: String }")

        when: "the inherited overload is the one that is invalid"
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            class First {
                @Introspected
                public record Filter(String text) {}
            }

            class Second {
                @Introspected
                public record Filter(String text) {}
            }

            class Base {
                @Query("first")
                @Batched
                String find(First.Filter filter) { return ""; }
            }

            @GraphQLApi
            class Api extends Base {
                @Query("second")
                String find(Second.Filter filter) { return ""; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@Batched applies only to @Field methods")
    }

    void "the setters of a generic input class are checked with the type arguments of each use"() {
        given:
        schema('''
            type Query { text(box: TextBox): String count(box: CountBox): String }
            input TextBox { value: String }
            input CountBox { value: Int }
            ''')

        when:
        buildBeanDefinition('test.Api', genericBox("Integer"))

        then:
        noExceptionThrown()

        when: "one of them has another type"
        buildBeanDefinition('test.Api', genericBox("java.time.LocalDate"))

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The input field CountBox.value has the type Int in the schema, which java.time.LocalDate does not map to")
    }

    private static String genericBox(String count) {
        '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            class Box<T> {
                private T value;
                public T getValue() { return value; }
                public void setValue(T value) { this.value = value; }
            }

            @GraphQLApi
            class Api {
                @Query
                String text(Box<String> box) { return ""; }

                @Query
                String count(Box<''' + count + '''> box) { return ""; }
            }
            '''
    }

    void "a resolver that uses a type another processor generates is bound in the round the type exists"() {
        given:
        schema(SCHEMA + '''
            extend type Query { shelf: Shelf }
            type Shelf { name: String! }
            ''')
        extraProcessors << new ShelfGenerator()

        when: "the resolver of Query.shelf is postponed to the round after the one that generates Shelf"
        def files = newJavaParser().generate('test.Api', TYPES + '''
            @io.micronaut.graphql.annotation.GraphQLApi
            class ShelfApi {
                @io.micronaut.graphql.annotation.Query
                Shelf shelf() { return null; }
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
            ''' + annotated(RESOLVERS) + '''
            }
            ''')

        then: "the module is checked and indexed with both classes"
        module(files).bindings() as Set == ["@query.books", "@query.book", "@mutation.addBook", "Book.author", "@query.shelf"] as Set
    }

    void "a field that a renamed constructor parameter names needs the introspection that reads it by that name: #description"() {
        given:
        schema("type Query { book: Book }\ntype Book { label: String }")

        when:
        Throwable failure = null
        try {
            buildBeanDefinition('test.Api', """
            package test;

            ${annotation}
            class Book {
                private final String title;

                Book(@io.micronaut.graphql.annotation.GraphQLName("label") String title) {
                    this.title = title;
                }

                public String getTitle() {
                    return title;
                }
                ${members}
            }
            ${others}

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            """)
        } catch (Throwable e) {
            failure = e
        }

        then:
        message == null ? failure == null : failure?.message?.contains(message)

        where:
        description                                  | annotation                                                       | members                                            | others                                                                        | message
        "introspected"                               | "@io.micronaut.core.annotation.Introspected"                     | ""                                                 | ""                                                                            | null
        "not introspected, which another class may introspect" | ""                                                   | ""                                                 | ""                                                                            | null
        "introspected by another class"              | ""                                                               | ""                                                 | "@io.micronaut.core.annotation.Introspected(classes = Book.class) class BookIntrospection { }" | null
        "not introspected, with a property of the field's name" | ""                                                  | "public String getLabel() { return title; }"       | ""                                                                            | null
        "introspected without it, with a property of the field's name" | '@io.micronaut.core.annotation.Introspected(excludes = "title")' | "public String getLabel() { return title; }" | ""                                                                    | null
        "introspected without it"                    | '@io.micronaut.core.annotation.Introspected(excludes = "title")' | ""                                                 | ""                                                                            | "The field Book.label reads the property title of test.Book, which @GraphQLName names label, but a property is read by that name only through bean introspection, and the introspection of test.Book does not include the property"
        "introspected without it, with a property of the field's name that it renames" | '@io.micronaut.core.annotation.Introspected(excludes = "title")' | '@io.micronaut.graphql.annotation.GraphQLName("caption") public String getLabel() { return title; }' | "" | "The field Book.label reads the property title of test.Book, which @GraphQLName names label, but a property is read by that name only through bean introspection, and the introspection of test.Book names the property label of that name in Java caption, so the field is always null"
        "introspected without annotation metadata, which keeps a constructor's" | "@io.micronaut.core.annotation.Introspected(annotationMetadata = false)" | "" | ""                                                              | null
    }

    void "a field of a type that another class may introspect is checked against the getter of its name, or the one renamed for it: label: #fieldType"() {
        given:
        schema("type Query { book: Book }\ntype Book { label: ${fieldType} }")

        when:
        Throwable failure = null
        try {
            buildBeanDefinition('test.Api', '''
            package test;

            class Book {
                @io.micronaut.graphql.annotation.GraphQLName("label")
                public java.util.List<String> getTitles() {
                    return null;
                }

                public String getLabel() {
                    return null;
                }
            }

            @io.micronaut.core.annotation.Introspected(classes = Book.class)
            class BookIntrospection {
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            ''')
        } catch (Throwable e) {
            failure = e
        }

        then:
        message == null ? failure == null : failure?.message?.contains(message)

        where:
        fieldType  | message
        "String"   | null
        "[String]" | null
        "Int"      | "The field Book.label"
    }

    void "a field that a renamed property may be read for compiles with a warning when only another class could introspect its type: #description"() {
        given:
        schema("type Query { book: Book }\ntype Book { label: String }")

        when:
        buildBeanDefinition('test.Api', """
            package test;

            ${annotation}
            class Book {
                @io.micronaut.graphql.annotation.GraphQLName("label")
                public String getTitle() {
                    return null;
                }
                ${members}
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            """)

        then:
        warning == null ? warnings().every { !it.contains("Book.label") } : warnings().any { it.contains(warning) }

        where:
        description                                          | annotation                                   | members                                          | warning
        "introspected"                                       | "@io.micronaut.core.annotation.Introspected" | ""                                               | null
        "not introspected"                                   | ""                                           | ""                                               | "The field Book.label reads the property title of test.Book, which @GraphQLName names label, but a property is read by that name only through bean introspection, and test.Book is not annotated with @Introspected or @Serdeable: unless another class introspects it, with @Introspected(classes = ...), the field is always null"
        "not introspected, with a getter of the field's name" | ""                                          | "public String getLabel() { return null; }"      | null
        "not introspected, with a getter of the field's name that does not fit" | ""                        | "public java.util.List<String> getLabel() { return null; }" | "The field Book.label is read as the property title of test.Book, which @GraphQLName names label, only if another class introspects test.Book with @Introspected(classes = ...): otherwise the property label is read, which does not fit the field"
    }

    void "a name that the #member of an introspection list twice is read once"() {
        given:
        schema("type Query { book: Book }\ntype Book { label: String }")

        when:
        buildBeanDefinition('test.Api', """
            package test;

            @io.micronaut.core.annotation.Introspected(${member} = {"${property}", "${property}"})
            class Book {
                public String getLabel() {
                    return null;
                }

                public String getTitle() {
                    return null;
                }
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            """)

        then:
        noExceptionThrown()

        where:
        member     | property
        "includes" | "label"
        "excludes" | "title"
    }

    void "a property's empty @GraphQLName keeps its name in Java, whatever its constructor parameter names it"() {
        given:
        schema("type Query { book: Book }\ntype Book { label: String }")

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.GraphQLName;

            @io.micronaut.core.annotation.Introspected(excludes = "title")
            class Book {
                private final String title;
                private final String label;

                Book(@GraphQLName("label") String title, @GraphQLName("caption") String label) {
                    this.title = title;
                    this.label = label;
                }

                public String getTitle() {
                    return title;
                }

                @GraphQLName("")
                public String getLabel() {
                    return label;
                }
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            ''')

        then:
        noExceptionThrown()
    }

    void "the enum of the getter renamed for a field is bound when the getter of the field's name fits it too"() {
        given:
        schema("type Query { book: Book }\ntype Book { status: Status }\nenum Status { UNPUBLISHED PUBLISHED }")

        when:
        def files = newJavaParser().generate('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.GraphQLName;

            enum State {
                @GraphQLName("UNPUBLISHED") DRAFT,
                PUBLISHED
            }

            class Book {
                @GraphQLName("status")
                public State getState() {
                    return null;
                }

                public Object getStatus() {
                    return null;
                }
            }

            @io.micronaut.core.annotation.Introspected(classes = Book.class)
            class BookIntrospection {
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            ''')

        then:
        module(files).enumValues().contains("Status.UNPUBLISHED=DRAFT")
    }

    void "the enums of both getters a field may be read from must bind its values to the same constants"() {
        given:
        schema("type Query { book: Book }\ntype Book { status: Status }\nenum Status { READY PENDING }")

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.GraphQLName;

            enum Phase {
                READY,
                PENDING
            }

            enum Stage {
                @GraphQLName("READY") PENDING,
                @GraphQLName("PENDING") READY
            }

            class Book {
                @GraphQLName("status")
                public Stage getStage() {
                    return null;
                }

                public Phase getStatus() {
                    return null;
                }
            }

            @io.micronaut.core.annotation.Introspected(classes = Book.class)
            class BookIntrospection {
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The value READY of the enum Status is bound to Phase.READY and to Stage.PENDING")
    }

    void "the enum of a getter that does not fit a field leaves no binding behind for the getter renamed for it"() {
        given:
        schema("type Query { book: Book }\ntype Book { phase: Phase }\nenum Phase { READY DONE }")

        when:
        def files = newJavaParser().generate('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.GraphQLName;

            enum OldPhase {
                @GraphQLName("READY") OLD
            }

            enum NewPhase {
                READY,
                DONE
            }

            class Book {
                @GraphQLName("phase")
                public NewPhase getCurrent() {
                    return null;
                }

                public OldPhase getPhase() {
                    return null;
                }
            }

            @io.micronaut.core.annotation.Introspected(classes = Book.class)
            class BookIntrospection {
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            ''')

        then:
        module(files).enumValues().contains("Phase.READY=READY")
        !module(files).enumValues().contains("Phase.READY=OLD")
    }

    void "the enum of the getter of a field's name stays bound when the getter renamed for the field does not fit it"() {
        given:
        schema("type Query { book: Book }\ntype Book { genre: Genre }\nenum Genre { FICTION HISTORY }")

        when:
        def files = newJavaParser().generate('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.GraphQLName;

            enum Kind {
                @GraphQLName("FICTION") NOVEL,
                HISTORY
            }

            class Book {
                public Kind getGenre() {
                    return null;
                }

                @GraphQLName("genre")
                public java.util.List<String> getGenres() {
                    return null;
                }
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            ''')

        then:
        module(files).enumValues().toList() == ["Genre.FICTION=NOVEL", "Genre.HISTORY=HISTORY"]
    }

    void "the class of a getter that does not fit a field is not bound to the field's type: #description"() {
        given:
        schema("""
            type Query { book: Book ${field} }
            type Book { part: Chapter }
            type Chapter { pages: Int title: String }
            type Section { pages: Int }
            """)

        when:
        GeneratedGraphQLModule module = GeneratedModules.load(newJavaParser().generate('test.Api', """
            package test;

            import io.micronaut.graphql.annotation.*;

            class Part {
                public Integer getPages() {
                    return null;
                }
            }

            class Opening {
                public Integer getPages() {
                    return null;
                }

                public String getTitle() {
                    return null;
                }
            }

            class Book {
                public Part getPart() {
                    return null;
                }

                @GraphQLName("part")
                public Opening getOpening() {
                    return null;
                }
            }

            @GraphQLApi
            class Api {
                @Query
                Book book() { return null; }

                ${method}
            }
            """))

        then:
        module.typeNames().toList() == typeNames
        module.fieldProperties().findAll { it.startsWith("test.Part#") } == fieldProperties

        where:
        description               | field              | method                                    | typeNames                                                             | fieldProperties
        "bound to no other type"  | ""                 | ""                                        | ["test.Book=Book", "test.Opening=Chapter"]                            | []
        "bound to another type"   | "section: Section" | "@Query Part section() { return null; }"  | ["test.Book=Book", "test.Opening=Chapter", "test.Part=Section"]       | ["test.Part#pages=pages"]
    }

    void "only the checks that are kept give warnings, each once and in order: #description"() {
        given:
        schema("type Query { book: Book } type Book { item: Item } type Item { size: Int title: String }")

        when:
        newJavaParser().generate('test.Api', renamedItem(partMembers, TITLE, ""))

        then:
        diagnostics(Diagnostic.Kind.WARNING, Diagnostic.Kind.MANDATORY_WARNING) == expected

        where:
        description                 | partMembers | expected
        "only the renamed one fits" | ""          | ["The field Item.size reads the property amount of test.Whole", "The field Book.item is read as the property whole of test.Book"]
        "both fit"                  | TITLE       | ["The field Item.size reads the property count of test.Part", "The field Item.size reads the property amount of test.Whole"]
    }

    void "the errors and warnings of a check are given where it is kept: #description"() {
        given:
        schema("type Query { book: Book part: Item } type Book { item: Item } type Item { size: Int title: String }")

        when:
        newJavaParser().generate('test.Api', renamedItem("", wholeMembers, "@Query ${type} part() { return null; }"))

        then:
        thrown(RuntimeException)
        diagnostics(Diagnostic.Kind.ERROR).any { it.contains("No resolver method or property resolves the field Item.title: test.Part has no property title") }
        !diagnostics(Diagnostic.Kind.ERROR).any { it.contains("test.Whole") }
        diagnostics(Diagnostic.Kind.WARNING, Diagnostic.Kind.MANDATORY_WARNING) == expected

        where:
        description                                   | wholeMembers | type                            | expected
        "neither fits"                                | ""           | "java.util.Map<String, Object>" | ["The field Item.size reads the property count of test.Part"]
        "the one that does not fit is used elsewhere" | TITLE        | "Part"                          | ["The field Item.size reads the property amount of test.Whole", "The field Book.item is read as the property whole of test.Book", "The field Item.size reads the property count of test.Part"]
    }

    void "a field is read from the getter renamed for it when the getter of its name does not fit it"() {
        given:
        schema("type Query { book: Book }\ntype Book { label: String }")

        when:
        List<String> index = moduleIndex("field", '''
            package test;

            class Book {
                @io.micronaut.graphql.annotation.GraphQLName("label")
                public String getTitle() {
                    return null;
                }

                public java.util.List<String> getLabel() {
                    return null;
                }
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            ''')

        then: "as the index decides which of them an introspection that another class declares is read by"
        index == ["test.Book#label=title"]
    }

    void "a field that a renamed getter names needs an introspection that carries the name: #description"() {
        given:
        schema("type Query { book: Book }\ntype Book { label: String }")

        when:
        Throwable failure = null
        try {
            buildBeanDefinition('test.Api', """
            package test;

            ${annotation}
            class Book {
                @io.micronaut.graphql.annotation.GraphQLName("label")
                public String getTitle() {
                    return null;
                }
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            """)
        } catch (Throwable e) {
            failure = e
        }

        then:
        message == null ? failure == null : failure?.message?.contains(message)

        where:
        description                                | annotation                                                              | message
        "introspected"                             | "@io.micronaut.core.annotation.Introspected"                            | null
        "introspected without annotation metadata" | "@io.micronaut.core.annotation.Introspected(annotationMetadata = false)" | "The field Book.label reads the property title of test.Book, which @GraphQLName names label, but a property is read by that name only through bean introspection, and the introspection of test.Book is generated without annotation metadata"
    }

    void "a field that a renamed record component names needs an introspection that carries the name: #description"() {
        given:
        schema("type Query { book: Book }\ntype Book { label: String }")

        when:
        Throwable failure = null
        try {
            buildBeanDefinition('test.Api', """
            package test;

            ${annotation}
            record Book(${component} String title) {
                ${accessor}
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            """)
        } catch (Throwable e) {
            failure = e
        }

        then:
        message == null ? failure == null : failure?.message?.contains(message)

        where:
        description                                     | annotation                                                               | component                                                 | accessor                                                                                       | message
        "a renamed accessor, introspected"              | "@io.micronaut.core.annotation.Introspected"                             | ""                                                        | '@io.micronaut.graphql.annotation.GraphQLName("label") public String title() { return title; }' | null
        "a renamed component, without metadata"         | "@io.micronaut.core.annotation.Introspected(annotationMetadata = false)" | '@io.micronaut.graphql.annotation.GraphQLName("label")' | ""                                                                                             | null
        "a renamed accessor, without metadata"          | "@io.micronaut.core.annotation.Introspected(annotationMetadata = false)" | ""                                                        | '@io.micronaut.graphql.annotation.GraphQLName("label") public String title() { return title; }' | "The field Book.label reads the property title of test.Book, which @GraphQLName names label, but a property is read by that name only through bean introspection, and the introspection of test.Book is generated without annotation metadata"
    }

    void "the class generated for the module builds the definitions of its SDL files and lists its resolver methods"() {
        given:
        String sdl = SCHEMA.replace("author: String!", "author: String!\n            excerpt: String")
        schema(sdl)

        when:
        def files = newJavaParser().generate('test.Api', TYPES + '''
            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
            ''' + annotated(RESOLVERS) + '''
                @io.micronaut.graphql.annotation.Field
                @io.micronaut.graphql.annotation.Batched
                java.util.Map<Book, String> excerpt(@io.micronaut.graphql.annotation.Source java.util.List<Book> books) { return java.util.Map.of(); }
            }
            ''')
        GeneratedGraphQLModule module = GeneratedModules.load(files)

        then: "the definitions are those of the SDL file"
        module.files() == ["graphql/schema.graphqls"] as String[]
        module.hashes() == [ModuleWriter.sha256(sdl)] as String[]
        AstPrinter.printAst(new Document(module.definitions()[0].toList())) == AstPrinter.printAst(new Document(GeneratedModuleWriter.parse(sdl)))
        module.apis() == ["test.Api"] as String[]

        and: "the resolver methods are listed with the fields they resolve"
        module.resolvers().collect { [it.beanType(), it.method(), it.parameterTypes().toList(), it.operation(), it.typeName(), it.field(), it.batched()] } == [
                ["test.Api", "books", ["java.lang.Integer"], "query", null, "books", false],
                ["test.Api", "book", ["java.lang.String"], "query", null, "book", false],
                ["test.Api", "addBook", ["test.BookInput"], "mutation", null, "addBook", false],
                ["test.Api", "author", ["test.Book"], null, "Book", "author", false],
                ["test.Api", "excerpt", ["java.util.List"], null, "Book", "excerpt", true]]
    }

    void "a field of a record of whose components only some are bean properties is read from the one that fits it: #description"() {
        given: "a record whose accessors are properties only if they are annotated"
        schema("type Query { book: Book }\ntype Book { label: String }")

        when:
        List<String> index = moduleIndex("field", """
            package test;

            import io.micronaut.context.annotation.BeanProperties;
            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.GraphQLName;

            @BeanProperties(accessKind = BeanProperties.AccessKind.FIELD)
            record Book(String title, ${type} label) {
                @GraphQLName("label")
                ${titleAnnotation}
                public String title() {
                    return title;
                }

                ${labelAnnotation}
                public ${type} label() {
                    return label;
                }
            }

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                Book book() { return null; }
            }
            """)

        then:
        index == ["test.Book#label=" + read]
        warnings().any { it.contains("The field Book.label is read as the ") } == (read == "title")

        where:
        description                                                | type                     | titleAnnotation           | labelAnnotation                                   | read
        "a property of the field's name"                           | "String"                 | ""                        | '@GraphQLName("caption") @Introspected.Property'  | "label"
        "a property of the field's name that does not fit"         | "java.util.List<String>" | ""                        | '@GraphQLName("caption") @Introspected.Property'  | "title"
        "a component of the field's name"                          | "String"                 | "@Introspected.Property"  | ""                                                | "label"
        "a component of the field's name that does not fit"        | "java.util.List<String>" | "@Introspected.Property"  | ""                                                | "title"
    }

    void "the class generated for the module lists the object type of each class the schema's object types are bound to"() {
        given:
        schema('''
            type Query {
                books: [Book!]!
                search(text: String!): [SearchResult]
                node(id: ID!): Node
                shelf: Shelf
                page: BookPage
                writers: [Writer]
            }
            interface Node { id: ID! }
            type Book implements Node { id: ID! title: String! author: Author }
            type Magazine implements Node { id: ID! issue: String! }
            union SearchResult = Book | Magazine
            type Author { name: String! }
            type Writer { name: String! }
            type Shelf { label: String! }
            type BookPage { items: [Book!]! }
            ''')

        when:
        def files = newJavaParser().generate('test.Api', '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;
            import org.jspecify.annotations.Nullable;

            sealed interface Result permits Book, Mag {}

            @Introspected
            record Book(String id, String title, @Nullable Penman author) implements Result {}

            @Introspected
            @GraphQLName("Magazine")
            record Mag(String id, String issue) implements Result {}

            @Introspected
            record Penman(String name) {}

            @Introspected
            record Author(String name) {}

            final class Shelves {
                @Introspected
                record Shelf(String label) {}
            }

            @Introspected
            record Page<T>(List<T> items) {}

            @GraphQLApi
            class Api {
                @Query
                List<Book> books() { return List.of(); }

                @Query
                List<Result> search(String text) { return List.of(); }

                @Query
                @Nullable Result node(String id) { return null; }

                @Query
                Shelves.@Nullable Shelf shelf() { return null; }

                @Query
                @Nullable Page<Book> page() { return null; }

                @Query
                List<Author> writers() { return List.of(); }
            }
            ''')
        GeneratedGraphQLModule module = GeneratedModules.load(files)

        then: "the classes bound to object types and the permitted subtypes of the sealed type of the interface and the union"
        module.typeNames().toList() == ["test.Book=Book", "test.Mag=Magazine", "test.Penman=Author", "test.Shelves\$Shelf=Shelf"]

        and: "not a class that its name resolves to another type than the one it is bound to, nor a generic class"
        module.typeNames().every { !it.startsWith("test.Author=") && !it.startsWith("test.Page=") }
    }

    void "the optional elements of an output list are checked by the type they wrap, and are nullable"() {
        given:
        schema("type Query { names: [String] counts: [$counts] }")

        when:
        String message = null
        try {
            build('''
                @Query java.util.List<java.util.Optional<String>> names() { return java.util.List.of(); }
                @Query java.util.List<java.util.OptionalInt> counts() { return java.util.List.of(); }
                ''')
        } catch (RuntimeException e) {
            message = e.message
        }

        then:
        error == null ? message == null : message.contains(error)

        where:
        counts   | error
        "Int"    | null
        "Int!"   | "is non-null in the schema, but int is declared nullable"
        "[Int]"  | "is a list in the schema, but int is not a collection"
    }

    void "an argument or list element of type InputValue<#wrapped> is checked by the type inside both"() {
        given:
        schema("type Query { value(value: $type): String values(values: [$type]): String }")

        when:
        String message = null
        try {
            build("""
                @Query @Nullable String value(io.micronaut.graphql.InputValue<$wrapped> value) { return null; }
                @Query @Nullable String values(java.util.List<io.micronaut.graphql.InputValue<$wrapped>> values) { return null; }
                """)
        } catch (RuntimeException e) {
            message = e.message
        }

        then:
        error == null ? message == null : message.contains(error)

        where:
        wrapped                                       | type    | error
        "java.util.Optional<Integer>"                 | "Int"   | null
        "java.util.OptionalInt"                       | "Int"   | null
        "java.util.Optional<java.util.List<Integer>>" | "[Int]" | null
        "java.util.Optional<Integer>"                 | "[Int]" | "is a list in the schema, but java.lang.Integer is not a collection"
    }

    void "arrays of optional values are checked as lists"() {
        given:
        schema('''
            type Query {
                rows(values: [[Int]]): String
                counts: [Int]
            }
            ''')
        String counts = '@Query java.util.OptionalInt[] counts() { return new java.util.OptionalInt[0]; }'

        when:
        build('@Query @Nullable String rows(java.util.List<java.util.OptionalInt[]> values) { return ""; }\n' + counts)

        then:
        noExceptionThrown()

        when:
        build('@Query @Nullable String rows(java.util.List<java.util.OptionalInt> values) { return ""; }\n' + counts)

        then:
        RuntimeException e = thrown()
        e.message.contains("is a list in the schema, but int is not a collection")
    }

    void "a schema directory set as a system property, as by another compilation in the same JVM, is not read"() {
        given: "a schema that the resolvers do not match, in a directory that only a system property names"
        Path other = Files.createDirectory(libraryDir.resolve("other"))
        Files.writeString(other.resolve("other.graphqls"), "type Query { other: String }")
        options.remove(GraphQLApiVisitor.SCHEMA_DIR_OPTION)
        System.setProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION, other.toString())

        when:
        newJavaParser().generate('test.Api', TYPES + '''
            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
            ''' + annotated(RESOLVERS) + '''
            }
            ''')

        then: "the compilation reads only its own options, and has none that locates its SDL files"
        def e = thrown(RuntimeException)
        e.message.contains("The GraphQL annotation processor cannot find the project directory")
        !e.message.contains("The schema has no field")

        cleanup:
        System.clearProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION)
    }

    static final String LIBRARY = '''
        package library;

        import io.micronaut.core.annotation.Introspected;
        import io.micronaut.graphql.annotation.*;

        @Introspected
        record Book(String title) {}

        @GraphQLApi
        class LibraryApi {
            @Query
            java.util.List<Book> books() { return java.util.List.of(); }
        }
        '''

    static final String APP = '''
        package app;

        import io.micronaut.graphql.annotation.*;

        @GraphQLApi
        class AppApi {
            @Query
            int count() { return 0; }
        }
        '''

    void "a module is checked against the schema and the resolvers of a library it depends on, whose SDL file has the same name"() {
        given: "a library compiled with its own graphql/schema.graphqls"
        classpath << library('''
            type Query { books: [Book!]! }
            type Book { title: String! }
            ''')

        and: "an application whose graphql/schema.graphqls extends the library's query type"
        schema("extend type Query { count: Int! }")

        when:
        GraphQLModule module = module(newJavaParser().generate('app.AppApi', APP))
        Class<?> moduleClass = lastModuleClass

        then: "the application's module describes its own file and resolvers only"
        module.files() == ["graphql/schema.graphqls"] as String[]
        module.bindings() == ["@query.count"] as String[]

        and: "it refers to the library's module, so that Gradle compiles it again when the library's changes"
        module.annotationType() != null
        moduleClass.declaredFields*.type*.name.contains(Files.list(classpath[0].resolve("io/micronaut/graphql/generated")).toList().find { it.fileName.toString().startsWith(GraphQLModule.CLASS_PREFIX) }
                .fileName.toString().replace(".class", "").with { "io.micronaut.graphql.generated." + it })
    }

    void "a module whose SDL #description that a library defines fails the build"() {
        given:
        classpath << library('''
            type Query { books: [Book!]! }
            type Book { title: String! }
            ''')
        schema(sdl)

        when:
        newJavaParser().generate('app.AppApi', APP)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description              | sdl                                                                | message
        "defines a type"         | "extend type Query { count: Int! } type Book { isbn: String }"     | "graphql/schema.graphqls:1:35: The GraphQL type Book is defined both by the module of library.LibraryApi, in graphql/schema.graphqls:3:13 and by this module, in graphql/schema.graphqls:1:35. Define each type in one module, and add to it in the others with 'extend type'"
        "defines a field"        | "extend type Query { count: Int! books: [Book!]! }"                | "graphql/schema.graphqls:1:33: The GraphQL field Query.books is defined both by the module of library.LibraryApi, in graphql/schema.graphqls:2:26 and by this module, in graphql/schema.graphqls:1:33"
        "defines the query type" | "type Query { count: Int! }"                                       | "graphql/schema.graphqls:1:1: The GraphQL type Query is defined both by the module of library.LibraryApi, in graphql/schema.graphqls:2:13"
    }

    void "a library's SDL larger than a class file constant is read whole"() {
        given: "a library whose SDL is longer than 65535 bytes of UTF-8"
        String description = "é" * 40_000
        classpath << library('''
            type Query { books: [Book!]! }
            "''' + description + '''"
            type Book { title: String! }
            ''')
        schema("extend type Query { count: Int! }")

        when:
        def files = newJavaParser().generate('app.AppApi', APP)

        then:
        module(files).bindings() == ["@query.count"] as String[]

        when: "the library's class is read"
        Path classFile = Files.list(classpath[0].resolve("io/micronaut/graphql/generated")).toList().find { it.fileName.toString().startsWith(GraphQLModule.CLASS_PREFIX) }
        GraphQLModule library = (GraphQLModule) new URLClassLoader([classpath[0].toUri().toURL()] as URL[], GraphQLApiVisitorSpec.classLoader)
                .loadClass("io.micronaut.graphql.generated." + (classFile.fileName.toString() - ".class"))
                .getAnnotation(GraphQLModule)

        then: "its SDL is held in several constants"
        library.schema().length == 2
        library.schema().join("").contains(description)
    }

    /**
     * Compiles the library, with the given SDL, and returns the directory of its classes.
     */
    private Path library(String sdl) {
        Path dir = Files.createTempDirectory(libraryDir, "schema")
        Files.writeString(dir.resolve("schema.graphqls"), sdl)
        String appDir = options[GraphQLApiVisitor.SCHEMA_DIR_OPTION]
        options[GraphQLApiVisitor.SCHEMA_DIR_OPTION] = dir.toString()
        try {
            return compiledLibrary('library.LibraryApi', LIBRARY)
        } finally {
            options[GraphQLApiVisitor.SCHEMA_DIR_OPTION] = appDir
        }
    }

    void "a module that the processor cannot locate the SDL files of fails to compile: #description"() {
        given:
        options.clear()
        options.putAll(processorOptions.collectEntries { name, value -> [name, value == "SCHEMA_DIR" ? schemaDir.toString() : value] })

        when:
        build(RESOLVERS)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                            | processorOptions                                                          | message
        "no option, and no project directory"  | [:]                                                                       | "The GraphQL annotation processor cannot find the project directory, so it cannot read the SDL files from src/main/resources/graphql. Set the annotation processor option micronaut.graphql.schema.dir to the absolute path of the directory of the module's SDL files, or micronaut.graphql.schema.mode to code-first if the module has none"
        "a relative directory"                 | ["micronaut.graphql.schema.dir": "src/graphql"]                           | "Set the option to an absolute path"
        "a directory with no SDL file"         | ["micronaut.graphql.schema.dir": "SCHEMA_DIR"]                            | "has no SDL file (.graphqls, .gqls, .graphql)"
        "schema-first with no SDL file"        | ["micronaut.graphql.schema.dir": "SCHEMA_DIR", "micronaut.graphql.schema.mode": "schema-first"] | "has no SDL file"
        "a directory that does not exist"      | ["micronaut.graphql.schema.dir": "/does/not/exist"]                       | "The directory of the GraphQL schema files, /does/not/exist, does not exist"
        "an unknown mode"                      | ["micronaut.graphql.schema.mode": "sdl"]                                  | "The annotation processor option micronaut.graphql.schema.mode is sdl, which is none of schema-first and code-first"
    }

    void "the generated class of the module lists the SDL files it was compiled with, and no index or copy is written"() {
        given:
        schema(SCHEMA)

        when:
        def files = newJavaParser().generate('test.Api', TYPES + '''
            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
            ''' + annotated(RESOLVERS) + '''
            }
            ''')
        GeneratedGraphQLModule generated = GeneratedModules.load(files)

        then:
        generated.files() == ["graphql/schema.graphqls"] as String[]
        generated.hashes() == [ModuleWriter.sha256(SCHEMA)] as String[]
        module(files).files() == ["graphql/schema.graphqls"] as String[]
        files.every { !it.toUri().toString().contains("/META-INF/micronaut/graphql/modules/") }

        and: "the schema directory, in which the runtime looks for files added since"
        generated.root() == "graphql"
    }

    void "the generated class of a module whose schema directory is the root of the classpath gives it as the empty path"() {
        given: "the SDL files in src/main/resources"
        Path resources = Files.createDirectories(schemaDir.resolve("src/main/resources"))
        Files.writeString(resources.resolve("schema.graphqls"), SCHEMA)
        options[GraphQLApiVisitor.SCHEMA_DIR_OPTION] = resources.toString()

        when:
        def files = newJavaParser().generate('test.Api', TYPES + '''
            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
            ''' + annotated(RESOLVERS) + '''
            }
            ''')
        GeneratedGraphQLModule generated = GeneratedModules.load(files)

        then: "the runtime looks for files added since in the whole classpath entry"
        generated.files() == ["schema.graphqls"] as String[]
        generated.root() == ""
    }

    void "a schema-first module cannot define a directive with @GraphQLDirectiveDefinition"() {
        given:
        schema(SCHEMA)

        when:
        newJavaParser().generate('test.Api', TYPES + '''
            @io.micronaut.graphql.annotation.GraphQLApi
            @io.micronaut.graphql.annotation.GraphQLDirectiveDefinition("directive @audited on FIELD_DEFINITION")
            class Api {
            ''' + annotated(RESOLVERS) + '''
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@GraphQLDirectiveDefinition defines a directive of the schema that the processor generates for a code-first module, but this module has SDL files")
    }

    void "a code-first module reads no schema directory, and describes the schema it generates"() {
        given: "no project directory, and no schema directory"
        options.clear()
        options["micronaut.graphql.schema.mode"] = "code-first"

        when:
        def files = newJavaParser().generate('test.Api', TYPES + '''
            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                String hello() { return "hi"; }
            }
            ''')
        def generated = module(files).files()

        then:
        generated.length == 1
        generated[0].startsWith("META-INF/micronaut/graphql/generated/")
        GeneratedModules.load(files).files() == generated
        files.any { it.toUri().toString().endsWith("/" + generated[0]) }

        and: "no schema directory, as an SDL file added to one would not be read either"
        GeneratedModules.load(files).root() == null
    }

    void "#description is rejected without a schema"() {
        given:
        options.clear()
        options["micronaut.graphql.schema.mode"] = "code-first"

        when:
        build(resolvers)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                     | resolvers                                                                  | message
        "a field method with no source" | '@Field String author(Book book) { return ""; }'                           | "A @Field method needs a @Source parameter"
        "a source outside @Field"       | '@Query String author(@Source Book book) { return ""; }'                   | "@Source applies only to parameters of @Field methods"
        "a default of another type"     | '@Query String count(@io.micronaut.graphql.annotation.Argument(defaultValue = "\\"x\\"") int count) { return ""; }' | "Invalid default value"
        "a batched root method"         | '@Query @Batched String author() { return ""; }'                           | "@Batched applies only to @Field methods"
        "a batched method with a value" | '@Field @Batched String author(@Source java.util.List<Book> books) { return ""; }' | "A @Batched method must return a Map from each object to its value"
        "a batched method argument"     | '@Field @Batched java.util.List<String> author(@Source java.util.List<Book> books, String style) { return null; }' | "A @Batched method takes no field arguments"
        "a subscription without stream" | '@Subscription Book added() { return null; }'                              | "A @Subscription method must return a Publisher"
        "a batch environment outside @Batched" | '@Query String name(org.dataloader.BatchLoaderEnvironment environment) { return ""; }' | "Only a @Batched method can take a BatchLoaderEnvironment"
        "a batched set with a list result" | '@Field @Batched java.util.List<String> author(@Source java.util.Set<Book> books) { return null; }' | "A @Batched method with a @Source Set must return a Map"
        "a batched set with a stream result" | '@Field @Batched java.util.concurrent.Flow.Publisher<String> author(@Source java.util.Set<Book> books) { return null; }' | "A @Batched method with a @Source Set must return a Map"
        "a batched sorted set source"   | '@Field @Batched java.util.Map<Book, String> author(@Source java.util.SortedSet<Book> books) { return null; }' | "they are given as: a java.util.LinkedHashSet, which java.util.SortedSet is not"
        "a batched array list source"   | '@Field @Batched java.util.Map<Book, String> author(@Source java.util.ArrayList<Book> books) { return null; }' | "they are given as: a java.util.List, which java.util.ArrayList is not"
        "a batch map keyed by another type" | '@Field @Batched java.util.Map<String, String> author(@Source java.util.List<Book> books) { return null; }' | "must key it by the objects of its @Source parameter: a test.Book is not a java.lang.String"
        "a batch map class keyed by another type" | '@Field @Batched Names author(@Source java.util.List<Book> books) { return null; }\n static class Names extends java.util.HashMap<String, String> {}' | "must key it by the objects of its @Source parameter: a test.Book is not a java.lang.String"
        "a nested single result"        | '@Query java.util.concurrent.CompletionStage<java.util.concurrent.CompletableFuture<Book>> book() { return null; }' | "cannot return a java.util.concurrent.CompletableFuture inside a java.util.concurrent.CompletionStage"
        "a publisher in a single result" | '@Query java.util.concurrent.CompletionStage<java.util.concurrent.Flow.Publisher<Book>> book() { return null; }' | "as only the outer one is awaited"
        "a nested batch result"         | '@Field @Batched java.util.concurrent.CompletionStage<java.util.concurrent.CompletionStage<java.util.List<String>>> author(@Source java.util.List<Book> books) { return null; }' | "as only the outer one is awaited"
        "an unordered batch result"     | '@Field @Batched java.util.Set<String> author(@Source java.util.List<Book> books) { return null; }' | "A @Batched method must return a Map from each object to its value"
        "two root annotations"          | '@Query @Mutation Book book() { return null; }'                            | "A method can have only one of @Query, @Mutation, @Subscription and @Field"
    }

    void "an object named Mutation is not a root when the schema definition names the roots"() {
        given:
        schema("schema { query: Query }\n" + SCHEMA)

        when: "no method resolves Mutation.addBook"
        BeanDefinition<?> definition = build(RESOLVERS.replace("@Mutation\n        Book addBook(BookInput input) { return null; }", ""))

        then:
        definition.getExecutableMethods().size() == 3
    }

    void "a mutation root that an extension of the implicit schema names is bound"() {
        given:
        schema(SCHEMA.replace("type Mutation", "type Changes") + "\nextend schema { mutation: Changes }")

        when:
        BeanDefinition<?> definition = build(RESOLVERS)

        then:
        definition.getExecutableMethods().size() == 4
    }

    void "a sealed type may bind to a union whose members an extension in another file adds"() {
        given:
        schema('''
            type Query { search: [SearchResult!]! }
            union SearchResult = Book
            type Book { title: String! }
            ''')
        Files.writeString(schemaDir.resolve("authors.graphqls"), '''
            extend union SearchResult = Author
            type Author { name: String! }
            ''')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            sealed interface SearchResult permits Book, Author {}

            @Introspected
            record Book(String title) implements SearchResult {}

            @Introspected
            record Author(String name) implements SearchResult {}

            @GraphQLApi
            class Api {
                @Query
                java.util.List<SearchResult> search() { return java.util.List.of(); }
            }
            ''')

        then:
        definition != null
    }

    void "an enum of a library whose constants have bodies is the class of its values in an interface of the schema"() {
        given: "the class file of such an enum is abstract, and permits the class of each constant"
        classpath << compiledLibrary('lib.Media', '''
            package lib;

            import io.micronaut.core.annotation.Introspected;

            public sealed interface Media permits Media.Channel, Media.Film {

                String getTitle();

                @Introspected
                enum Channel implements Media {
                    NEWS { @Override public String getTitle() { return "News"; } },
                    SPORT { @Override public String getTitle() { return "Sport"; } };

                    @Override public abstract String getTitle();
                }

                @Introspected
                final class Film implements Media {
                    @Override public String getTitle() { return "Film"; }
                }
            }
            ''')
        schema('''
            type Query { media: Media channel: Media }
            interface Media { title: String }
            type Channel implements Media { title: String }
            type Film implements Media { title: String }
            ''')

        when:
        def files = newJavaParser().generate('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                lib.Media media() { return null; }

                @Query
                lib.Media.Channel channel() { return null; }
            }
            ''')

        then:
        GeneratedModules.load(files).typeNames().toList() == ['lib.Media$Channel=Channel', 'lib.Media$Film=Film']
    }

    void "an object type that a field reaches through #description is validated: #message"() {
        given:
        schema(sdl)

        when:
        buildBeanDefinition('test.Api', """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            ${java}

            @GraphQLApi
            class Api {
                @Query
                java.util.List<${returnType}> search() { return java.util.List.of(); }
            }
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                   | returnType     | message
        "a sealed type's union"       | "SearchResult" | "No resolver method or property resolves the field Author.name: test.Author has no property name"
        "a non-sealed interface"      | "Node"         | "No resolver method or property resolves the field Book.title: test.Book has no property title"
        "a sealed interface"          | "Node"         | "No resolver method or property resolves the field Author.name: test.Author has no property name"
        "a union, to a non-member"    | "SearchResult" | "The field Query.search element has the union type SearchResult, but test.Shelf, which its values can be, maps to the type Shelf, which is not a member of the union SearchResult"
        "an interface, to a type that does not implement it" | "Node" | "The field Query.search element has the interface type Node, but test.Shelf, which its values can be, maps to the type Shelf, which does not implement the interface Node"
        "a type named after none"     | "SearchResult" | "The field Query.search element has the union type SearchResult, but test.Magazine, which its values can be, maps to no object type of the schema"
        "a record whose superclass is named after a member" | "SearchResult" | "The field Query.search element has the union type SearchResult, but test.Receipt, which its values can be, maps to no object type of the schema"

        sdl << [
                '''
                type Query { search: [SearchResult!]! }
                union SearchResult = Book | Author
                type Book { title: String! }
                type Author { name: String! }
                ''',
                '''
                type Query { search: [Node!]! }
                interface Node { id: ID! }
                type Book implements Node { id: ID! title: String! }
                ''',
                '''
                type Query { search: [Node!]! }
                interface Node { id: ID! }
                type Book implements Node { id: ID! }
                type Author implements Node { id: ID! name: String! }
                ''',
                '''
                type Query { search: [SearchResult!]! }
                union SearchResult = Book
                type Book { title: String! }
                type Shelf { size: Int! }
                ''',
                '''
                type Query { search: [Node!]! }
                interface Node { id: ID! }
                type Book implements Node { id: ID! }
                type Shelf { id: ID! }
                ''',
                '''
                type Query { search: [SearchResult!]! }
                union SearchResult = Book
                type Book { title: String! }
                ''',
                '''
                type Query { search: [SearchResult!]! }
                union SearchResult = Book | Record
                type Book { title: String! }
                type Record { id: ID! }
                '''
        ]
        java << [
                """
                sealed interface SearchResult permits Book, Author {}
                @Introspected record Book(String title) implements SearchResult {}
                @Introspected record Author(String fullName) implements SearchResult {}
                """,
                """
                interface Node { String id(); }
                @Introspected record Book(String id) implements Node {}
                """,
                """
                sealed interface Node permits Book, Author { String id(); }
                @Introspected record Book(String id) implements Node {}
                @Introspected record Author(String id) implements Node {}
                """,
                """
                sealed interface SearchResult permits Book, Shelf {}
                @Introspected record Book(String title) implements SearchResult {}
                @Introspected record Shelf(int size) implements SearchResult {}
                """,
                """
                sealed interface Node permits Book, Shelf { String id(); }
                @Introspected record Book(String id) implements Node {}
                @Introspected record Shelf(String id) implements Node {}
                """,
                """
                sealed interface SearchResult permits Book, Magazine {}
                @Introspected record Book(String title) implements SearchResult {}
                @Introspected record Magazine(String title) implements SearchResult {}
                """,
                """
                sealed interface SearchResult permits Book, Receipt {}
                @Introspected record Book(String title) implements SearchResult {}
                @Introspected record Receipt(String id) implements SearchResult {}
                """
        ]
    }

    void "a class that is renamed to a possible type of an interface that is not sealed is checked: #description"() {
        given:
        schema(RENAMED_SCHEMA)
        if (inLibrary) {
            classpath << compiledLibrary('test.Node', 'package test;\n' + RENAMED_TYPES)
        }

        when:
        buildBeanDefinition('test.Api', 'package test;\n' + (inLibrary ? '' : RENAMED_TYPES) + RENAMED_API)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("No resolver method or property resolves the field Book.title: test.BookImpl has no property title")

        where:
        description              | inLibrary
        "of the compilation"     | false
        "of a library"           | true
    }

    void "a class that is renamed to a possible type of an interface that is not sealed is bound to it"() {
        given:
        schema(RENAMED_SCHEMA.replace("title: String!", ""))

        when:
        GeneratedGraphQLModule module = GeneratedModules.load(newJavaParser().generate('test.Api', 'package test;\n' + RENAMED_TYPES + RENAMED_API))

        then:
        module.typeNames().contains("test.BookImpl=Book")
    }

    void "an object type that a field reaches through an interface, which its Java types resolve, is valid"() {
        given:
        schema('''
            type Query { search: [Node!]! }
            interface Node { id: ID! }
            type Book implements Node { id: ID! title: String! }
            type Author implements Node { id: ID! name: String! }
            ''')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            interface Node { String id(); }

            @Introspected
            record Book(String id, String title) implements Node {}

            @Introspected
            record Author(String id) implements Node {}

            @GraphQLApi
            class Api {
                @Query
                java.util.List<Node> search() { return java.util.List.of(); }

                @Field
                String name(@Source Author author) { return author.id(); }
            }
            ''')

        then: "the resolver of Author.name counts"
        definition != null
    }

    void "the Upload scalar binds to a file of a multipart request, or to what the application maps to it: #parameter"() {
        given:
        options[GraphQLApiVisitor.SCALARS_OPTION] = "java.net.URI=Upload"
        schema(uploadSchema(argument))

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.Api', uploads("@Mutation String attach(" + parameter + ") { return \"\"; }"))

        then:
        definition.getExecutableMethods().size() == 2

        where:
        argument            | parameter
        "file: Upload!"     | "CompletedFileUpload file"
        "file: Upload"      | "@Nullable CompletedFileUpload file"
        "file: Upload"      | "java.util.Optional<CompletedFileUpload> file"
        "file: Upload"      | "io.micronaut.graphql.InputValue<CompletedFileUpload> file"
        "files: [Upload!]!" | "java.util.List<CompletedFileUpload> files"
        "files: [Upload!]!" | "CompletedFileUpload[] files"
        "album: AlbumInput" | "Album album"
        "album: AlbumInput" | "java.util.Map<String, Object> album"
        "file: Upload"      | "Object file"
        "file: Upload"      | "Asset file"
        "files: [Upload!]"  | "java.util.List<Asset> files"
        "file: Upload"      | "java.net.URI file"
        "file: Upload"      | "@GraphQLScalar(\"Upload\") String file"
    }

    void "a type that is not a file of a multipart request does not bind to the Upload scalar: #parameter"() {
        given:
        schema(uploadSchema(argument))

        when:
        buildBeanDefinition('test.Api', uploads("@Mutation String attach(" + parameter + ") { return \"\"; }"))

        then:
        def e = thrown(RuntimeException)
        e.message.contains(what + " has the type Upload in the schema, a file of a multipart request, which " + type + " does not map to. Use"
                + " io.micronaut.http.multipart.CompletedFileUpload, or map the type to a scalar of the application with @GraphQLScalar(\"Upload\")")

        where:
        argument            | parameter                                 | what                                           | type
        "file: Upload"      | "String file"                             | "The argument Mutation.attach(file)"           | "java.lang.String"
        "file: Upload"      | "byte[] file"                             | "The argument Mutation.attach(file)"           | "byte[]"
        "file: Upload"      | "CompletedFileUpload[] file"              | "The argument Mutation.attach(file)"           | "io.micronaut.http.multipart.CompletedFileUpload[]"
        "file: Upload"      | "java.util.List<CompletedFileUpload> file" | "The argument Mutation.attach(file)"          | "java.util.List<io.micronaut.http.multipart.CompletedFileUpload>"
        "files: [Upload!]!" | "java.util.List<java.io.InputStream> files" | "The argument Mutation.attach(files) element" | "java.io.InputStream"
        "album: AlbumInput" | "TextAlbum album"                         | "The input field AlbumInput.cover"             | "java.lang.String"
    }

    void "a field of the Upload scalar cannot return a file, only what the application maps to it"() {
        given:
        schema('scalar Upload\ntype Query { version: String cover: Upload }')

        when:
        buildBeanDefinition('test.Api', uploads("@Query Asset cover() { return null; }"))

        then:
        noExceptionThrown()

        when:
        buildBeanDefinition('test.Api', uploads("@Query CompletedFileUpload cover() { return null; }"))

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The field Query.cover has the type Upload in the schema, a file of a multipart request, which a field cannot return")
    }

    private static String uploadSchema(String argument) {
        return """
            scalar Upload
            type Query { version: String }
            type Mutation { attach($argument): String }
            input AlbumInput { cover: Upload! }
            """
    }

    private static String uploads(String member) {
        return """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.http.multipart.CompletedFileUpload;
            import org.jspecify.annotations.Nullable;

            @GraphQLScalar("Upload")
            record Asset(String url) {}

            @Introspected
            record Album(CompletedFileUpload cover) {}

            @Introspected
            record TextAlbum(String cover) {}

            @GraphQLApi
            class Api {
                @Query
                String version() { return ""; }

                $member
            }
            """
    }

    void "a list binds to a custom scalar, whose coercing may produce or consume one, as an argument and as a result"() {
        given:
        schema('scalar Tags\ntype Query { tagged(tags: Tags!): Tags! }')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                java.util.List<String> tagged(java.util.List<String> tags) { return tags; }
            }
            ''')

        then:
        definition.getExecutableMethods().first().methodName == "tagged"
    }

    void "an iterable class or a map mapped to a scalar binds to a built-in scalar, as an output and an input"() {
        given:
        options[GraphQLApiVisitor.SCALARS_OPTION] = "test.Codes=ID,test.Keys=ID"
        schema('''
            type Query {
                book(input: BookInput, words: String, codes: ID, labels: String, keys: ID): Book
                all(codes: [ID]): [String]
            }
            type Book { title: String words: String codes: ID labels: String keys: ID index: ID summary: String }
            input BookInput { words: String codes: ID labels: String keys: ID }
            ''')

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.*;

            @GraphQLScalar("String")
            class Words implements Iterable<String> {
                public Iterator<String> iterator() { return null; }
            }

            class Codes extends AbstractList<String> {
                public String get(int index) { return null; }
                public int size() { return 0; }
            }

            @GraphQLScalar("String")
            class Labels extends AbstractMap<String, String> {
                public Set<Map.Entry<String, String>> entrySet() { return null; }
            }

            class Keys extends AbstractMap<String, String> {
                public Set<Map.Entry<String, String>> entrySet() { return null; }
            }

            @Introspected
            record Book(String title, Words words, Codes codes, Labels labels, Keys keys) {}

            @Introspected
            record BookInput(Words words, Codes codes, Labels labels, Keys keys) {}

            @GraphQLApi
            class Api {
                @Query Book book(BookInput input, Words words, Codes codes, Labels labels, Keys keys) { return null; }
                @Query List<Words> all(List<Codes> codes) { return null; }
                @Field @Batched Map<Book, Words> summary(@Source List<Book> books) { return null; }
                @Field @Batched List<Keys> index(@Source List<Book> books) { return null; }
            }
            ''')

        then:
        noExceptionThrown()
    }

    void "#description does not bind to a type of the schema that is not a list: #type"() {
        given:
        options[GraphQLApiVisitor.SCALARS_OPTION] = "test.Codes=ID"
        schema("type Query { find(value: ${input}): ${output} }\n${types}")

        when:
        buildBeanDefinition('test.Api', """
            package test;

            import io.micronaut.graphql.annotation.*;
            import java.util.*;

            @GraphQLScalar("String")
            abstract class Words implements Iterable<String> {
            }

            abstract class Codes extends AbstractList<String> {
            }

            abstract class Names implements Iterable<String> {
            }

            @GraphQLApi
            class Api {
                @Query
                ${type} find(${type} value) { return null; }
            }
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The field Query.find ${message}")
        e.message.contains("The argument Query.find(value) ${message}")

        where:
        description                                 | type                                | input    | output   | types                             | message
        "a list"                                    | "List<String>"                      | "String" | "String" | ""                                | "is not a list in the schema, but java.util.List is a collection"
        "a list whose elements are mapped"          | '@GraphQLScalar("String") List<String>' | "String" | "String" | ""                            | "is not a list in the schema, but java.util.List is a collection"
        "an array of a mapped class"                | "Words[]"                           | "String" | "String" | ""                                | "is not a list in the schema, but test.Words is a collection"
        "an iterable class that nothing maps"       | "Names"                             | "String" | "String" | ""                                | "is not a list in the schema, but test.Names is a collection"
        "a class mapped to a scalar, for an object" | "Words"                             | "ItemInput" | "Item"  | "type Item { size: Int } input ItemInput { size: Int }" | "is not a list in the schema, but test.Words is a collection"
        "a class mapped to a scalar, for an enum"   | "Codes"                             | "Kind"   | "Kind"   | "enum Kind { A }"                 | "is not a list in the schema, but test.Codes is a collection"
        "a class mapped to a scalar, for a number"  | "Codes"                             | "Int"    | "Int"    | ""                                | "has the type Int in the schema, which test.Codes does not map to"
    }

    void "a publisher of several values does not bind to a custom scalar, of which the field would take only the first value"() {
        given:
        schema('scalar Tags\ntype Query { tagged: Tags! }')

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                org.reactivestreams.Publisher<String> tagged() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The field Query.tagged is not a list in the schema, but org.reactivestreams.Publisher publishes several values")
    }

    void "a resolver that returns a subtype of Mono gives a custom scalar the one value it emits"() {
        given:
        schema('scalar Tags\ntype Query { tagged: Tags! }')

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            abstract class TagsResult extends reactor.core.publisher.Mono<java.util.List<String>> {
            }

            @GraphQLApi
            class Api {
                @Query
                TagsResult tagged() { return null; }
            }
            ''')

        then:
        noExceptionThrown()
    }

    void "a JDK Flow publisher of several values does not bind to a custom scalar either"() {
        given:
        schema('scalar Tags\ntype Query { tagged: Tags! }')

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                java.util.concurrent.SubmissionPublisher<String> tagged() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The field Query.tagged is not a list in the schema, but java.util.concurrent.SubmissionPublisher publishes several values")
    }

    void "the events of a publisher are of the type its Publisher supertype publishes, not of its own type argument"() {
        given:
        schema('type Query { x: Int }\ntype Subscription { counts: Int! }')

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            class Events<M> extends java.util.concurrent.SubmissionPublisher<String> {
            }

            @GraphQLApi
            class Api {
                @Query
                Integer x() { return null; }

                @Subscription
                Events<Integer> counts() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("has the type Int in the schema, which java.lang.String does not map to")
    }

    void "the events of a publisher are of the type argument its Publisher supertype is given, whichever parameter that is"() {
        given:
        schema('type Query { x: Int }\ntype Subscription { counts: Int! }')

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            interface Events<M, T> extends org.reactivestreams.Publisher<T> {
            }

            @GraphQLApi
            class Api {
                @Query
                Integer x() { return null; }

                @Subscription
                Events<Integer, String> counts() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("has the type Int in the schema, which java.lang.String does not map to")
    }

    void "a publisher whose Publisher supertype is given Object publishes values of any type, as a Publisher<Object> does"() {
        given:
        schema('type Query { x: Int }\ntype Subscription { counts: Int! }')

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            interface Events<M, T> extends org.reactivestreams.Publisher<T> {
            }

            @GraphQLApi
            class Api {
                @Query
                Integer x() { return null; }

                @Subscription
                Events<Boolean, Object> counts() { return null; }
            }
            ''')

        then:
        noExceptionThrown()
    }

    void "the GraphQLQuery alias binds to the query type"() {
        given:
        schema('type Query { greeting: String! }')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @GraphQLQuery("greeting")
                String hello() { return "hi"; }
            }
            ''')

        then:
        definition.getExecutableMethods().first().stringValue(io.micronaut.graphql.annotation.Query).get() == "greeting"
    }

    void "a Java input type built through constructor parameters adds no reflection entry, as bean introspection builds it"() {
        given:
        schema(SCHEMA)

        when:
        def files = newJavaParser().generate('test.Api', TYPES + """
            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
            """ + RESOLVERS.replace('@Query', '@io.micronaut.graphql.annotation.Query')
                .replace('@Mutation', '@io.micronaut.graphql.annotation.Mutation')
                .replace('@Field', '@io.micronaut.graphql.annotation.Field')
                .replace('@Source', '@io.micronaut.graphql.annotation.Source') + """
            }
            """)
        def config = files.find { it.toUri().toString().contains("META-INF/" + GraphQLApiVisitor.INPUTS_REFLECT_CONFIG) }

        then: "only the constructors of a Kotlin input class are looked up by reflection"
        !files.isEmpty()
        config == null
    }

    void "a Java enum must bind each value to the constant a dependency binds it to"() {
        given:
        schema(SCHEMA)

        when: "a library binds Genre.FICTION to the constant FICTION, and this module to NOVEL"
        withEnumValues(['Genre.FICTION=FICTION', 'Genre.HISTORY=HISTORY']) {
            build(RESOLVERS.replace("Book addBook(BookInput input)", "Book addBook(KindInput input)"))
        }

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The value FICTION of the enum Genre is bound to the constant FICTION of a Java enum of a dependency and to Kind.NOVEL")

        when: "this module binds the values to the same constants"
        BeanDefinition<?> definition = withEnumValues(['Genre.FICTION=FICTION', 'Genre.HISTORY=HISTORY']) {
            build(RESOLVERS)
        }

        then:
        definition.getExecutableMethods().size() == 4
    }

    void "a Java enum must bind each value to the constant of every dependency, whatever their order: #order"() {
        given:
        schema(SCHEMA)

        when: "this module binds Genre.FICTION to FICTION, as one library does, while another binds it to NOVEL"
        withEnumLibraries(libraries) {
            build(RESOLVERS)
        }

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The value FICTION of the enum Genre is bound to the constant NOVEL of a Java enum of a dependency and to Genre.FICTION")

        where:
        order             | libraries
        "FICTION, NOVEL"  | [['Genre.FICTION=FICTION', 'Genre.HISTORY=HISTORY'], ['Genre.FICTION=NOVEL']]
        "NOVEL, FICTION"  | [['Genre.FICTION=NOVEL'], ['Genre.FICTION=FICTION', 'Genre.HISTORY=HISTORY']]
    }

    void "@Secured array containing an expression fails compilation"() {
        given:
        schema("type Query { secret: String }")

        when:
        build('''
            @io.micronaut.security.annotation.Secured({"ADMIN", "#{user.admin}"})
            @Query
            String secret() { return "x"; }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("expression")
    }

    void "an access annotation that the default property fetcher would not check fails the build: #description"() {
        given:
        schema("type Query { secret: Secret } type Secret { code: String note: String }")

        when:
        build('@Query @Nullable Secret secret() { return null; }\n' + resolvers + '\n' + type)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                           | resolvers                                                                    | type                                                                                                                                                                                         | message
        "a property of a plain type"          | ""                                                         | 'public static class Secret { @jakarta.annotation.security.RolesAllowed("ADMIN") public String getCode() { return ""; } public String getNote() { return ""; } }'                               | 'The property code of test.Api$Secret has an access annotation, which is checked only for a type whose properties are read through bean introspection'
        "a plain type"                        | ""                                                         | '@io.micronaut.security.annotation.Secured("isAuthenticated()") public static class Secret { public String getCode() { return ""; } public String getNote() { return ""; } }'                  | 'test.Api$Secret has an access annotation, which is checked only for a type whose properties are read through bean introspection'
        "a property a @Field method resolves" | '@Field(type = "Secret") String code(@Source Secret secret) { return ""; }' | '@io.micronaut.core.annotation.Introspected public static class Secret { @jakarta.annotation.security.RolesAllowed("ADMIN") public String getCode() { return ""; } public String getNote() { return ""; } }' | 'The property code of test.Api$Secret has an access annotation, which has no effect, as a @Field method resolves the field Secret.code'
        "a property another one shadows" | '@Field(type = "Secret") String code(@Source Secret secret) { return ""; }' | '@io.micronaut.core.annotation.Introspected public static class Secret { @io.micronaut.graphql.annotation.GraphQLName("code") public String getDisplayCode() { return ""; } @jakarta.annotation.security.RolesAllowed("ADMIN") public String getCode() { return ""; } public String getNote() { return ""; } }' | 'The property code of test.Api$Secret has an access annotation, which has no effect, as a @Field method resolves the field Secret.code'
        "the second of two named for it" | '@Field(type = "Secret") String code(@Source Secret secret) { return ""; }' | '@io.micronaut.core.annotation.Introspected public static class Secret { @io.micronaut.graphql.annotation.GraphQLName("code") public String getCode() { return ""; } @io.micronaut.graphql.annotation.GraphQLName("code") @jakarta.annotation.security.RolesAllowed("ADMIN") public String getDisplayCode() { return ""; } public String getNote() { return ""; } }' | 'The property displayCode of test.Api$Secret has an access annotation, which has no effect, as a @Field method resolves the field Secret.code'
        "an introspection without metadata"   | ""                                                         | '@io.micronaut.core.annotation.Introspected(annotationMetadata = false) public static class Secret { @jakarta.annotation.security.RolesAllowed("ADMIN") public String getCode() { return ""; } public String getNote() { return ""; } }' | 'The property code of test.Api$Secret has an access annotation, which cannot be checked, as the introspection of test.Api$Secret is generated without annotation metadata'
        "a type, without metadata"            | ""                                                         | '@io.micronaut.core.annotation.Introspected(annotationMetadata = false) @io.micronaut.security.annotation.Secured("isAuthenticated()") public static class Secret { public String getCode() { return ""; } public String getNote() { return ""; } }' | 'test.Api$Secret has an access annotation, which cannot be checked, as the introspection of test.Api$Secret is generated without annotation metadata'
        "an excluded property"                | ""                                                         | '@io.micronaut.core.annotation.Introspected(excludes = "code") public static class Secret { @jakarta.annotation.security.RolesAllowed("ADMIN") public String getCode() { return ""; } public String getNote() { return ""; } }' | 'The property code of test.Api$Secret has an access annotation, which cannot be checked, as the introspection of test.Api$Secret does not include the property'
        "a property not included"             | ""                                                         | '@io.micronaut.core.annotation.Introspected(includes = "note") public static class Secret { @jakarta.annotation.security.RolesAllowed("ADMIN") public String getCode() { return ""; } public String getNote() { return ""; } }' | 'The property code of test.Api$Secret has an access annotation, which cannot be checked, as the introspection of test.Api$Secret does not include the property'
    }

    void "a property that a constructor parameter names for a field is checked against it, rather than the property of the field's Java name, #order"() {
        given:
        schema("type Query { book: Book } type Book { title: String }")

        when:
        BeanDefinition<?> definition = build('''
            @Query @Nullable Book book() { return null; }
            @io.micronaut.core.annotation.Introspected
            public static class Book {
                private final String displayTitle;
                public Book(@io.micronaut.graphql.annotation.GraphQLName("title") String displayTitle) { this.displayTitle = displayTitle; }
            ''' + getters + '''
            }
            ''')

        then:
        definition.getExecutableMethods()*.methodName == ["book"]

        where:
        order                    | getters
        "declared first"         | 'public String getDisplayTitle() { return displayTitle; } public Boolean getTitle() { return true; }'
        "declared after"         | 'public Boolean getTitle() { return true; } public String getDisplayTitle() { return displayTitle; }'
    }

    void "two properties that @GraphQLName names for the same field fail the compilation, whichever comes first: #order"() {
        given:
        schema("type Query { book: Book } type Book { title: String }")

        when:
        build('''
            @Query @Nullable Book book() { return null; }
            @io.micronaut.core.annotation.Introspected
            public static class Book {
            ''' + getters + '''
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("are both named title with @GraphQLName, so which of them the field Book.title reads would depend on their order: name only one of them for the field")

        where:
        order            | getters
        "title first"    | '@io.micronaut.graphql.annotation.GraphQLName("title") public Boolean getTitle() { return true; } @io.micronaut.graphql.annotation.GraphQLName("title") public String getDisplayTitle() { return ""; }'
        "title after"    | '@io.micronaut.graphql.annotation.GraphQLName("title") public String getDisplayTitle() { return ""; } @io.micronaut.graphql.annotation.GraphQLName("title") public Boolean getTitle() { return true; }'
    }

    void "two properties that @GraphQLName names for the same field compile when no field reads them by that name: #when"() {
        given:
        schema(sdl)

        when:
        BeanDefinition<?> definition = build('''
            @Query @Nullable Book book() { return null; }
            ''' + resolver + '''
            @io.micronaut.core.annotation.Introspected
            public static class Book {
                public String getId() { return "1"; }
                @io.micronaut.graphql.annotation.GraphQLName("title") public Boolean getTitle() { return true; }
                @io.micronaut.graphql.annotation.GraphQLName("title") public String getDisplayTitle() { return ""; }
            }
            ''')

        then:
        definition != null

        where:
        when                                | sdl                                                                                    | resolver
        "the schema has no such field"      | "type Query { book: Book } type Book { id: String }"                                   | ""
        "a @Field method resolves the field" | "type Query { book: Book } type Book { id: String title: String }"                    | '@Field(type = "Book") String title(@Source Book book) { return ""; }'
    }

    void "a property that @GraphQLName names by its own name is the one checked against its field, as the fetcher reads it"() {
        given:
        schema("type Query { book: Book } type Book { title: Boolean }")

        when:
        BeanDefinition<?> definition = build('''
            @Query @Nullable Book book() { return null; }
            @io.micronaut.core.annotation.Introspected
            public static class Book {
                public String getDisplayTitle() { return ""; }
                @io.micronaut.graphql.annotation.GraphQLName("title") public Boolean getTitle() { return true; }
            }
            ''')

        then:
        definition.getExecutableMethods()*.methodName == ["book"]
    }

    void "an introspected type with access annotations compiles, also with a field that a @Field method resolves"() {
        given:
        schema("type Query { secret: Secret } type Secret { code: String note: String }")

        when:
        BeanDefinition<?> definition = build('''
            @Query @Nullable Secret secret() { return null; }
            @Field(type = "Secret") String code(@Source Secret secret) { return ""; }
            @io.micronaut.core.annotation.Introspected
            @io.micronaut.security.annotation.Secured("ADMIN")
            public static class Secret {
                public String getCode() { return ""; }
                @jakarta.annotation.security.PermitAll
                public String getNote() { return ""; }
            }
            ''')

        then:
        definition.getExecutableMethods().size() == 2
    }

    void "the access annotations are checked for each use of a generic class, and a problem of two uses is reported once"() {
        given:
        schema("type Query { open: Page secret: Page } type Page { item: Item cursor: String } type Item { code: String }")

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;
            import jakarta.annotation.security.RolesAllowed;

            class Page<T> {
                public T getItem() { return null; }
                @RolesAllowed("ADMIN") public String getCursor() { return ""; }
            }
            class Open { public String getCode() { return ""; } }
            class Secret { @RolesAllowed("ADMIN") public String getCode() { return ""; } }

            @GraphQLApi
            class Api {
                @Query Page<Open> open() { return null; }
                @Query Page<Secret> secret() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The property code of test.Secret has an access annotation, which is checked only for a type")
        e.message.count("The property cursor of test.Page has an access annotation") == 1
    }

    void "the user of the request is bound from the request, not from a field argument"() {
        given:
        schema("type Query { me: String } type Book { id: ID! title: String! genre: Genre! author: String! } enum Genre { FICTION HISTORY }")

        when:
        BeanDefinition<?> definition = build('''
            @Query
            @Nullable String me(io.micronaut.security.authentication.Authentication authentication,
                                java.util.Optional<io.micronaut.security.authentication.Authentication> optional,
                                java.security.@Nullable Principal principal) { return null; }

            @Field
            @Batched
            java.util.Map<Book, String> author(@Source java.util.List<Book> books,
                                               io.micronaut.security.authentication.@Nullable Authentication authentication) { return null; }
            ''')

        then:
        definition.getExecutableMethods()*.methodName.toSet() == ["me", "author"] as Set
    }

    /**
     * Compiles with a dependency on the classpath whose Java enums bind the given values.
     */
    private <T> T withEnumValues(List<String> lines, Closure<T> build) {
        return withEnumLibraries([lines], build)
    }

    void "the types that have a text form bind to String and ID, and those mapped to a scalar to any scalar"() {
        given:
        options[GraphQLApiVisitor.SCALARS_OPTION] = "java.lang.StringBuilder=String"
        schema('''
            type Query {
                genre(like: String): String
                site(like: String): String
                number(like: ID): ID
                key: ID
                published: String
                email(like: String): String
                handle: ID
                text: String
                created: DateTime
                updated: DateTime
                day: Date
                flag: Date
                total: Long
                opens: Time
                closes(after: String): String
            }
            scalar DateTime
            scalar Date
            scalar Time
            scalar Long
            ''')

        when:
        build('''
            @Query Genre genre(Genre like) { return like; }
            @Query java.net.URI site(java.net.URI like) { return like; }
            @Query long number(Long like) { return 1; }
            @Query java.util.UUID key() { return null; }
            @Query java.time.LocalDate published() { return null; }
            @Query Email email(Email like) { return like; }
            @Query @io.micronaut.graphql.annotation.GraphQLScalar("ID") Handle handle() { return null; }
            @Query StringBuilder text() { return null; }
            @Query java.util.Date created() { return null; }
            @Query java.time.LocalDateTime updated() { return null; }
            @Query String day() { return null; }
            @Query @io.micronaut.graphql.annotation.GraphQLScalar("Date") boolean flag() { return true; }
            @Query int total() { return 1; }
            @Query java.time.OffsetTime opens() { return null; }
            @Query java.time.OffsetTime closes(java.time.OffsetTime after) { return after; }
        }

        @io.micronaut.graphql.annotation.GraphQLScalar("String")
        record Email(String value) {}

        record Handle(String value) {
            ''')

        then:
        noExceptionThrown()
    }

    void "a method that takes the environment of the field need not have a parameter for each argument"() {
        given:
        schema(SCHEMA.replace("books(first: Int)", "books(first: Int, genre: Genre)"))

        when:
        build(RESOLVERS.replace("@Nullable Integer first", "@Nullable Integer first, graphql.schema.DataFetchingEnvironment environment"))

        then:
        noExceptionThrown()
    }

    void "a nullable argument or input field binds to #description"() {
        given:
        schema("""
            type Query { find(filter: FilterInput, text: String$argumentDefault): String }
            input FilterInput { text: String$fieldDefault }
            """)

        when:
        buildBeanDefinition('test.Api', """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.InputValue;
            import org.jspecify.annotations.*;

            $annotation
            @Introspected
            record FilterInput($type text) {}

            $annotation
            @GraphQLApi
            class Api {
                @Query
                @Nullable String find(@Nullable FilterInput filter, $type text) { return null; }
            }
            """)

        then:
        noExceptionThrown()

        where:
        description                                    | annotation    | type                         | argumentDefault | fieldDefault
        "a type that says nothing of null"             | ""            | "String"                     | ""              | ""
        "a nullable type"                              | "@NullMarked" | "@Nullable String"           | ""              | ""
        "an optional value"                            | "@NullMarked" | "java.util.Optional<String>" | ""              | ""
        "an input value"                               | "@NullMarked" | "InputValue<String>"         | ""              | ""
        "a non-null type, with a default value"        | "@NullMarked" | "String"                     | ' = "a"'        | ' = "b"'
        "a type whose null a constraint rejects"       | ""            | "@jakarta.validation.constraints.NotNull String" | "" | ""
    }

    void "a nullable argument or input field with a default value binds to a primitive"() {
        given:
        schema('''
            type Query { find(filter: FilterInput, limit: Int = 10): String }
            input FilterInput { limit: Int = 10 }
            ''')

        when:
        build('''
            @Query String find(FilterInput filter, int limit) { return null; }
        }

        @Introspected
        record FilterInput(int limit) {
            ''')

        then:
        noExceptionThrown()
    }

    void "a @Valid of an InputValue, which does not validate the input object in it, fails the compilation: #use"() {
        given:
        schema("""
            type Query { find(filter: FilterInput): String all(filters: [FilterInput]): String each(filters: [FilterInput]): String }
            input FilterInput { text: String nested: NestedInput list: [NestedInput] }
            input NestedInput { text: String }
            """)

        when:
        String message = null
        try {
            buildBeanDefinition('test.Api', validated(use, type))
        } catch (RuntimeException e) {
            message = e.message
        }

        then:
        failing == null ? message == null : message.contains(failing + " is an InputValue with @Valid, which does not validate the input"
                + " object in it. Annotate its type argument instead, as in InputValue<@Valid Input>")

        and: "each once, though both a constructor parameter and its property have the annotation"
        failing == null || message.count("is an InputValue with @Valid") == 1

        where:
        use           | type                                       | failing
        "argument"    | "@Valid InputValue<FilterInput>"           | "The argument Query.find(filter)"
        "argument"    | "InputValue<@Valid FilterInput>"           | null
        "argument"    | "@Valid InputValue<@Valid FilterInput>"    | null
        "all"         | "@Valid InputValue<List<FilterInput>>"     | "The argument Query.all(filters)"
        "all"         | "@Valid InputValue<@Valid List<FilterInput>>" | null
        "all"         | "@Valid InputValue<List<@Valid FilterInput>>" | null
        "each"        | "List<@Valid InputValue<FilterInput>>"     | "The argument Query.each(filters) element"
        "each"        | "List<InputValue<@Valid FilterInput>>"     | null
        "component"   | "@Valid InputValue<NestedInput>"           | "The input field FilterInput.nested"
        "component"   | "InputValue<@Valid NestedInput>"           | null
        "property"    | "@Valid InputValue<NestedInput>"           | "The input field FilterInput.nested"
        "property"    | "InputValue<@Valid NestedInput>"           | null
        "field"       | "@Valid InputValue<NestedInput>"           | "The input field FilterInput.nested"
        "field"       | "InputValue<@Valid NestedInput>"           | null
        // each of a constructor parameter and its getter may have a @Valid: the getter's is what counts
        "component"   | "@Valid InputValue<@Valid NestedInput>"    | null
        "getter"      | "@Valid InputValue<@Valid NestedInput>"    | null
        "getter"      | "InputValue<@Valid NestedInput>"           | null
        "getter"      | "@Valid InputValue<NestedInput>"           | "The input field FilterInput.nested"
        "constructor" | "@Valid InputValue<NestedInput>"           | "The input field FilterInput.nested"
        "getter of an annotated constructor" | "InputValue<@Valid NestedInput>" | null
        "getter of a constructor with a type argument" | "@Valid InputValue<NestedInput>" | "The input field FilterInput.nested"
        "scalar"      | "@Valid InputValue<String>"                | null
    }

    void "a @Valid of an InputValue fails the compilation of a code-first module"() {
        given:
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST

        when:
        buildBeanDefinition('test.Api', """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.InputValue;
            import jakarta.validation.Valid;

            @Introspected
            record Filter(String text) {}

            @GraphQLApi
            class Api {
                @Query
                String find(@Valid InputValue<Filter> filter) { return null; }
            }
            """)

        then:
        RuntimeException e = thrown()
        e.message.contains("is an InputValue with @Valid, which does not validate the input object in it")
    }

    /**
     * @param use where the type is used: as an argument, or for a field of the input type
     * @param type the type, with its annotations
     */
    private static String validated(String use, String type) {
        String nested = use in ["component", "property", "field"] ? type : "InputValue<NestedInput>"
        String input = switch (use) {
            case "property" -> """
                class FilterInput {
                    private String text;
                    private InputValue<NestedInput> nested;
                    private List<NestedInput> list;
                    public String getText() { return text; }
                    public void setText(String text) { this.text = text; }
                    public ${type} getNested() { return nested; }
                    public void setNested(InputValue<NestedInput> nested) { this.nested = nested; }
                    public List<NestedInput> getList() { return list; }
                    public void setList(List<NestedInput> list) { this.list = list; }
                }"""
            // built through its constructor, whose parameters have no annotation
            case "field" -> """
                class FilterInput {
                    private final String text;
                    private final ${type} nested;
                    private final List<NestedInput> list;
                    FilterInput(String text, InputValue<NestedInput> nested, List<NestedInput> list) { this.text = text; this.nested = nested; this.list = list; }
                    public String getText() { return text; }
                    public InputValue<NestedInput> getNested() { return nested; }
                    public List<NestedInput> getList() { return list; }
                }"""
            case "getter" -> constructed("InputValue<NestedInput>", type)
            case "constructor" -> constructed(type, "InputValue<NestedInput>")
            case "getter of an annotated constructor" -> constructed("@Valid InputValue<NestedInput>", type)
            case "getter of a constructor with a type argument" -> constructed("InputValue<@Valid NestedInput>", type)
            default -> "record FilterInput(${use == "scalar" ? type : "String"} text, ${nested} nested, List<NestedInput> list) {}"
        }
        return """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.InputValue;
            import jakarta.validation.Valid;
            import java.util.List;

            @Introspected
            $input

            @Introspected
            record NestedInput(String text) {}

            @GraphQLApi
            class Api {
                @Query
                String find(${use == "argument" ? type : "FilterInput"} filter) { return null; }
                @Query
                String all(${use == "all" ? type : "List<FilterInput>"} filters) { return null; }
                @Query
                String each(${use == "each" ? type : "List<FilterInput>"} filters) { return null; }
            }
            """
    }

    private static String constructed(String parameter, String getter) {
        return """
                class FilterInput {
                    private final String text;
                    private final InputValue<NestedInput> nested;
                    private final List<NestedInput> list;
                    FilterInput(String text, ${parameter} nested, List<NestedInput> list) { this.text = text; this.nested = nested; this.list = list; }
                    public String getText() { return text; }
                    public ${getter} getNested() { return nested; }
                    public List<NestedInput> getList() { return list; }
                }"""
    }

    void "a nullable argument with a default value of null does not bind to a non-null type"() {
        given:
        schema("type Query { find(text: String = null): String }")

        when:
        build("@Query @Nullable String find(@org.jspecify.annotations.NonNull String text) { return null; }")

        then:
        RuntimeException e = thrown()
        e.message.contains("The argument Query.find(text) is nullable in the schema, but bound to a java.lang.String that cannot be null")
    }

    void "a field that a module adds to a type of a library needs what resolves it"() {
        given:
        classpath << library('''
            type Query { books: [Book!]! }
            type Book { title: String! }
            ''')
        schema("extend type Query { count: Int! }\nextend type Book { rating: Float }")

        when:
        newJavaParser().generate('app.AppApi', APP)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("graphql/schema.graphqls:2:20: No resolver method resolves the field Book.rating, which this module adds to a type of"
                + " a dependency, and no resolver method of this module returns a class for the type, whose property could give the field."
                + " Add a @Field method named rating to a @GraphQLApi bean")
    }

    void "a field that a module adds to a type of a library is resolved by #description"() {
        given:
        classpath << library('''
            type Query { books: [Book!]! }
            type Book { title: String! }
            ''')
        schema("extend type Query { count: Int! ${field} }\nextend type Book { rating: Float }")

        when:
        newJavaParser().generate('app.AppApi', APP.replace("@Query", resolver + "\n@Query"))

        then:
        noExceptionThrown()

        where:
        description                                | field        | resolver
        "a method"                                 | ""           | '@Field(type = "Book") Double rating(@Source Object book) { return null; }'
        "a property of a class that a method returns" | "best: Book" | '@Query Rated best() { return null; } @io.micronaut.core.annotation.Introspected record Rated(String title, Double rating) {}'
        "a map that a method returns"              | "best: Book" | '@Query java.util.Map<String, Object> best() { return null; }'
        "a value of any type that a method returns" | "best: Book" | '@Query Object best() { return null; }'
    }

    void "a module with the name of another module on its classpath fails the build"() {
        given: "a library, and a module that the same option names"
        options[ModuleWriter.MODULE_OPTION] = "books-api"
        classpath << library('''
            type Query { books: [Book!]! }
            type Book { title: String! }
            ''')
        schema("type Query { count: Int! }")

        when:
        newJavaParser().generate('app.AppApi', APP)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Another module on the classpath, with the @GraphQLApi classes library.LibraryApi, is also named books-api."
                + " Give each module, and each source set, that has @GraphQLApi classes a name of its own with the annotation"
                + " processor option micronaut.graphql.module")
    }

    void "a named module is compiled again with its own classes on the classpath, #description"() {
        given:
        options[ModuleWriter.MODULE_OPTION] = "app"
        schema("type Query { count: Int! ${field} }")
        classpath << compiledLibrary('app.AppApi', APP + other)
        if (!other.isEmpty()) {
            // as a build tool deletes the classes of a source that was deleted
            Files.walk(classpath[0]).filter { it.fileName.toString().contains("OtherApi") }.toList().each { Files.delete(it) }
        }
        schema("type Query { count: Int! }")

        when:
        GraphQLModule module = module(newJavaParser().generate('app.AppApi', APP))

        then:
        module.bindings() == ["@query.count"] as String[]
        module.apis() == ["app.AppApi"] as String[]

        where:
        description                   | field        | other
        "unchanged"                   | ""           | ""
        "with one of them deleted"    | "other: Int" | "\n@GraphQLApi class OtherApi { @Query Integer other() { return 1; } }"
    }

    void "a sealed type named after #description needs a subtype for each of its object types"() {
        given:
        schema(sdl)

        when:
        buildBeanDefinition('test.Api', """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            sealed interface ${name} permits Book, Author { String id(); }
            @Introspected record Book(String id) implements ${name} {}
            @Introspected record Author(String id) implements ${name} {}

            @GraphQLApi
            class Api {
                @Query
                java.util.List<${name}> search() { return java.util.List.of(); }
            }
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description    | name           | sdl | message
        "a union"      | "SearchResult" | "type Query { search: [SearchResult] } union SearchResult = Book | Author | Magazine type Book { id: ID } type Author { id: ID } type Magazine { id: ID }" | "The field Query.search element has the union type SearchResult, but no permitted subtype of test.SearchResult maps to Magazine, which its values can be. Permit a class for each, or remove it from the union"
        "an interface" | "Node"         | "type Query { search: [Node] } interface Node { id: ID } type Book implements Node { id: ID } type Author implements Node { id: ID } type Magazine implements Node { id: ID } type Shelf implements Node { id: ID }" | "The field Query.search element has the interface type Node, but no permitted subtype of test.Node maps to Magazine or Shelf, which its values can be. Permit a class for each, or remove it from the interface"
    }

    void "#description need not have a class for each object type of a union"() {
        given:
        schema("type Query { search: [SearchResult] } union SearchResult = Book | Author | Magazine type Book { id: ID } type Author { id: ID } type Magazine { id: ID }")

        when:
        buildBeanDefinition('test.Api', """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            ${types}

            @GraphQLApi
            class Api {
                @Query
                java.util.List<${type}> search() { return java.util.List.of(); }
            }
            """)

        then:
        noExceptionThrown()

        where:
        description                                     | type           | types
        "an interface that is not sealed"               | "SearchResult" | "interface SearchResult {} @Introspected record Book(String id) implements SearchResult {} @Introspected record Author(String id) implements SearchResult {}"
        "a sealed type that permits one that is not"    | "SearchResult" | "sealed interface SearchResult permits Book, Other {} @Introspected record Book(String id) implements SearchResult {} non-sealed interface Other extends SearchResult {}"
        "a sealed type that permits a class to extend"  | "SearchResult" | "sealed interface SearchResult permits Book, Author {} @Introspected record Book(String id) implements SearchResult {} @Introspected non-sealed class Author implements SearchResult { public String getId() { return null; } }"
        "a sealed type of some of its values"           | "Written"      | "sealed interface Written permits Book, Author {} @Introspected record Book(String id) implements Written {} @Introspected record Author(String id) implements Written {}"
    }

    void "an enum given to a generic class as its type argument is bound: #description"() {
        given:
        schema(sdl + " enum Genre { FICTION HISTORY }")

        when:
        def files = newJavaParser().generate('test.Api', """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;

            enum Genre { @GraphQLName("FICTION") NOVEL, HISTORY }

            @Introspected record Box<T>(T value) {}
            @Introspected record Boxes<T>(List<T> values) {}

            class Genres<T> {
                @Query T first() { return null; }
            }

            class Counts<T> {
                @Query int count(T genre) { return 0; }
            }

            @GraphQLApi
            class Api ${api}
            """)

        then:
        module(files).enumValues() as Set == ["Genre.FICTION=NOVEL", "Genre.HISTORY=HISTORY"] as Set

        where:
        description                        | sdl                                                                           | api
        "a field of an object type"        | "type Query { box: Box } type Box { value: Genre }"                           | "{ @Query Box<Genre> box() { return null; } }"
        "a list field of an object type"   | "type Query { box: Box } type Box { values: [Genre] }"                        | "{ @Query Boxes<Genre> box() { return null; } }"
        "a field of an input type"         | "type Query { count(box: BoxInput): Int } input BoxInput { value: Genre }"    | "{ @Query int count(Box<Genre> box) { return 0; } }"
        "a list field of an input type"    | "type Query { count(box: BoxInput): Int } input BoxInput { values: [Genre] }" | "{ @Query int count(Boxes<Genre> box) { return 0; } }"
        "the result of a resolver method"  | "type Query { first: Genre }"                                                 | "extends Genres<Genre> {}"
        "an argument of a resolver method" | "type Query { count(genre: Genre): Int }"                                     | "extends Counts<Genre> {}"
    }

    void "an enum given to a generic class as its type argument needs a constant for each value"() {
        given:
        schema("type Query { box: Box } type Box { value: Genre } enum Genre { FICTION HISTORY }")

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            enum Genre { FICTION }

            @io.micronaut.core.annotation.Introspected record Box<T>(T value) {}

            @GraphQLApi
            class Api {
                @Query Box<Genre> box() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The enum Genre has the value HISTORY, which test.Genre has no constant for")
    }

    void "a wildcard is checked and bound as its upper bound: #description"() {
        given:
        schema(sdl + " enum Genre { FICTION HISTORY }")

        when:
        def files = newJavaParser().generate('test.Api', wildcards(method))

        then:
        module(files).enumValues() as Set == ["Genre.FICTION=NOVEL", "Genre.HISTORY=HISTORY"] as Set

        where:
        description                                | sdl                                                                     | method
        "the elements of a result"                 | "type Query { all: [Genre] }"                                           | "List<? extends Genre> all() { return null; }"
        "the elements of an argument"              | "type Query { count(all: [Genre]): Int }"                               | "int count(List<? extends Genre> all) { return 0; }"
        "the elements of lists"                    | "type Query { all(of: [[Genre]]): [[Genre]] }"                          | "List<? extends List<? extends Genre>> all(List<? extends List<? extends Genre>> of) { return null; }"
        "an optional value"                        | "type Query { first: Genre }"                                           | "Optional<? extends Genre> first() { return null; }"
        "a type argument of a generic class"       | "type Query { box: Box } type Box { value: Genre }"                     | "Box<? extends Genre> box() { return null; }"
        "a type argument that bounds a wildcard"   | "type Query { box: Box } type Box { values: [Genre] }"                  | "Wildcards<Genre> box() { return null; }"
        "a class that is not final, and fits"      | "type Query { all: [Titled] } type Titled { genre: Genre }"             | "List<? extends Titled> all() { return null; }"
        "an interface that fits"                   | "type Query { all: [Titled] } type Titled { genre: Genre }"             | "List<? extends HasGenre> all() { return null; }"
        "an input class that is not final"         | "type Query { count(all: [TitledInput]): Int } input TitledInput { genre: Genre }" | "int count(List<? extends TitledInput> all) { return 0; }"
    }

    void "a type of the schema that no value of a wildcard can have fails the build: #description"() {
        given:
        schema(sdl + " enum Genre { FICTION HISTORY }")

        when:
        newJavaParser().generate('test.Api', wildcards(method))

        then:
        def e = thrown(RuntimeException)
        e.message.contains(error)

        where:
        description                          | sdl                                                                               | method                                                    | error
        "a final class for an enum"          | "type Query { all: [Genre] }"                                                     | "List<? extends Integer> all() { return null; }"          | "is the enum Genre in the schema, but java.lang.Integer is not an enum"
        "a record without the property"      | "type Query { all: [Label] } type Label { title: String }"                        | "List<? extends Label> all() { return null; }"            | "test.Label has no property title"
        "an input class without the field"   | "type Query { count(all: [LabelInput]): Int } input LabelInput { title: String }" | "int count(List<? extends Label> all) { return 0; }"      | "test.Label has no constructor parameter or writable property named title"
    }

    void "a wildcard whose values can fit where its bound does not is not checked: #description"() {
        given:
        schema(sdl + " enum Genre { FICTION HISTORY }")

        when:
        def files = newJavaParser().generate('test.Api', wildcards(method))

        then: "nothing that the bound has is bound"
        module(files).enumValues().length == 0
        GeneratedGraphQLModule generated = GeneratedModules.load(files)
        generated.fieldProperties().length == 0
        generated.inputProperties().length == 0

        where:
        description                                    | sdl                                                                         | method
        "a class whose subclass can have the property" | "type Query { all: [Titled] } type Titled { genre: Genre title: String }"   | "List<? extends Titled> all() { return null; }"
        "an interface that an enum can implement"      | "type Query { all: [Genre] }"                                               | "List<? extends HasGenre> all() { return null; }"
        "a class of numbers"                           | "type Query { all(of: [Int]): [Int] }"                                      | "List<? extends Number> all(List<? extends Number> of) { return null; }"
        "an interface of texts"                        | "type Query { all(of: [String]): [String] }"                                | "List<? extends CharSequence> all(List<? extends CharSequence> of) { return null; }"
        "a class whose subclass can be a list"         | "type Query { all: [[Int]] }"                                               | "List<? extends Titled> all() { return null; }"
        "a subclass that an argument is not built as"  | "type Query { count(all: [TitledInput]): Int } input TitledInput { genre: Genre title: String }" | "int count(List<? extends TitledInput> all) { return 0; }"
        "an enum, for which Kotlin writes a wildcard"  | "type Query { count(all: [Genre]): Int }"                                   | "int count(List<? extends Short> all) { return 0; }"
        "a generic class, for which Kotlin can write one" | "type Query { all: [Titled] } type Titled { title: String }"             | "List<? extends Box<String>> all() { return null; }"
        "a list, which is not final"                   | "type Query { count(all: [[Genre]]): Int }"                                 | "int count(List<? extends List<Integer>> all) { return 0; }"
        "a list whose elements can fit"                | "type Query { all: [[Titled]] } type Titled { title: String }"              | "List<? extends List<? extends Titled>> all() { return null; }"
        "a lower bound"                                | "type Query { all(of: [Genre]): [Genre] }"                                  | "List<? super Genre> all(List<? super Genre> of) { return null; }"
        "no bound"                                     | "type Query { all(of: [Genre]): [Genre] }"                                  | "List<?> all(List<?> of) { return null; }"
        "the bound Object"                             | "type Query { all(of: [Genre]): [Genre] }"                                  | "List<? extends Object> all(List<? extends Object> of) { return null; }"
        "a class with a list of itself"                | "type Query { all: [Tree] } type Tree { children: [Tree] title: String }"   | "List<? extends Tree> all() { return null; }"
    }

    void "a class that does not fit fails the build where it is used itself, whatever wildcard it bounds"() {
        given:
        schema("type Query { all: [Titled] one: Titled } type Titled { genre: Genre title: String } enum Genre { FICTION HISTORY }")

        when:
        newJavaParser().generate('test.Api', wildcards(first + " @Query " + second))

        then:
        def e = thrown(RuntimeException)
        e.message.contains("No resolver method or property resolves the field Titled.title: test.Titled has no property title")

        where:
        first                                          | second
        "List<? extends Titled> all() { return null; }" | "Titled one() { return null; }"
        "Titled one() { return null; }"                | "List<? extends Titled> all() { return null; }"
    }

    void "each use of a generic class is checked with its type arguments"() {
        given:
        schema('''
            type Query { first(input: BoxInput): BookPage second(input: BoxInput): BookPage }
            type BookPage { items: [Book] }
            type Book { title: String }
            input BoxInput { value: Int }
            ''')

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected record Page<T>(java.util.List<T> items) {}
            @Introspected record Box<T>(T value) {}
            @Introspected record Book(String title) {}
            @Introspected record Magazine(int issue) {}

            @GraphQLApi
            class Api {
                @Query Page<Book> first(Box<Integer> input) { return null; }
                @Query Page<Magazine> second(Box<String> input) { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("No resolver method or property resolves the field Book.title: test.Magazine has no property title")
        e.message.contains("The input field BoxInput.value has the type Int in the schema, which java.lang.String does not map to")
    }

    void "a generic class whose property has a use of the class with ever longer type arguments is checked"() {
        given:
        schema("type Query { node(input: NodeInput): Node } type Node { value: String child: Node } input NodeInput { child: NodeInput }")

        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected record Node<T>(String value, Node<java.util.Map<T, T>> child) {}
            @Introspected record NodeInput<T>(NodeInput<java.util.Map<T, T>> child) {}

            @GraphQLApi
            class Api {
                @Query Node<String> node(NodeInput<String> input) { return null; }
            }
            ''')

        then:
        noExceptionThrown()
    }

    void "an array of a type that gives one value later is a list of such types"() {
        given:
        schema("type Query { titles: String }")

        when:
        build("@Query reactor.core.publisher.Mono<String>[] titles() { return null; }")

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The field Query.titles is not a list in the schema, but reactor.core.publisher.Mono is a collection")
    }

    void "the root fields that no method resolves are reported by operation, in the order query, mutation and subscription"() {
        given:
        schema("type Subscription { c: Int } type Mutation { b: Int } type Query { a: Int d: Int }")

        when:
        build("@Query Integer d() { return 1; }")

        then:
        def e = thrown(RuntimeException)
        List<Integer> positions = ["Query.a", "Mutation.b", "Subscription.c"].collect { e.message.indexOf("resolves the field " + it) }
        !positions.contains(-1)
        positions == positions.toSorted()
        SchemaValidator.rootTypes(new graphql.schema.idl.SchemaParser().parse(Files.readString(schemaDir.resolve("schema.graphqls")))).keySet().toList() ==
                ["query", "mutation", "subscription"]
    }

    void "a parameter of a class compiled without the names of its parameters cannot name an argument"() {
        given: "a class whose class file has no parameter names, as javac writes it without -parameters"
        classpath << unnamedLibrary()
        schema("type Query { find(title: String): String search(filter: FilterInput): String } input FilterInput { title: String }")

        when:
        newJavaParser().generate('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api extends lib.Finder {
                @Query String search(lib.Filter filter) { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Parameter 1 of lib.Finder.find has no name, as its class was compiled without the names of its"
                + " parameters. Compile the class with the -parameters option of javac, or name the parameter with @GraphQLName")
        e.message.contains("Parameter 1 of the constructor of lib.Filter has no name")
    }

    void "a parameter of a class compiled from its source, or that has an annotation that names it, can have any name"() {
        given:
        classpath << unnamedLibrary()
        schema("type Query { named(title: String): String own(arg0: String): String }")

        when:
        newJavaParser().generate('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api extends lib.Named {
                @Query String own(String arg0) { return null; }
            }
            ''')

        then:
        noExceptionThrown()
    }

    void "a parameter that is bound from the request needs no name"() {
        given:
        classpath << unnamedLibrary()
        schema("type Query { me: String }")

        when:
        newJavaParser().generate('test.Api', '''
            package test;

            @io.micronaut.graphql.annotation.GraphQLApi
            class Api extends lib.User {
            }
            ''')

        then:
        noExceptionThrown()
    }

    /**
     * Compiles classes that name no parameter in their class files.
     */
    private Path unnamedLibrary() {
        Path library = Files.createTempDirectory(libraryDir, "unnamed-library")
        Map<String, String> sources = [
                Finder: "public class Finder { @io.micronaut.graphql.annotation.Query public String find(String title) { return title; } }",
                Named : "public class Named { @io.micronaut.graphql.annotation.Query public String named(@io.micronaut.graphql.annotation.GraphQLName(\"title\") String title) { return title; } }",
                User  : "public class User { @io.micronaut.graphql.annotation.Query public String me(java.security.Principal principal) { return null; } }",
                Filter: "@io.micronaut.core.annotation.Introspected public class Filter { private final String title; public Filter(String title) { this.title = title; } public String getTitle() { return title; } }"
        ]
        List<String> files = sources.collect { name, source ->
            Path file = library.resolve(name + ".java")
            Files.writeString(file, "package lib;\n" + source)
            file.toString()
        }
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, (["-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path")] + files) as String[])
        assert result == 0
        files.each { Files.delete(Path.of(it)) }
        return library
    }

    /**
     * Compiles with dependencies on the classpath, in order, whose Java enums bind the given values.
     */
    private <T> T withEnumLibraries(List<List<String>> libraries, Closure<T> build) {
        libraries.eachWithIndex { List<String> lines, int i ->
            classpath << library("EnumLibrary" + i, "@GraphQLModule(name = \"enum library " + i + "\", enumValues = {"
                    + lines.collect { '"' + it + '"' }.join(", ") + "})")
        }
        return build.call()
    }

    /**
     * Compiles the class that the processor generates in a library, with the given annotation, to
     * a directory that the compilations of the test then have on their classpath.
     */
    private Path library(String id, String annotation) {
        Path library = Files.createTempDirectory(libraryDir, "graphql-library")
        Path source = library.resolve("GraphQLModule_" + id + ".java")
        Files.writeString(source, "package io.micronaut.graphql.generated;\n"
                + "import io.micronaut.graphql.annotation.GraphQLModule;\n"
                + annotation + "\npublic final class GraphQLModule_" + id + " {}\n")
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path"), source.toString())
        assert result == 0
        Files.delete(source)
        return library
    }

    /**
     * Compiles a module, and writes the classes and resources it generates to a directory that the
     * compilations of the test then have on their classpath, as a library's jar.
     */
    private Path compiledLibrary(String className, String source) {
        Path library = Files.createTempDirectory(libraryDir, "graphql-library")
        for (JavaFileObject file : newJavaParser().generate(className, source)) {
            String path = file.toUri().toString()
            if (path.startsWith("mem:///CLASS_OUTPUT/")) {
                Path target = library.resolve(path.substring("mem:///CLASS_OUTPUT/".length()))
                Files.createDirectories(target.parent)
                file.openInputStream().withCloseable { Files.copy(it, target) }
            }
        }
        return library
    }

    /**
     * @return the annotation of the class that the compilation generated for the module, defined
     * with the classes of the libraries it compiled against, which its fields refer to
     */
    private GraphQLModule module(Iterable<? extends JavaFileObject> files) {
        JavaFileObject file = files.find { it.toUri().toString().contains("/io/micronaut/graphql/generated/GraphQLModule_") }
        assert file != null
        byte[] bytes = file.openInputStream().withCloseable { it.readAllBytes() }
        ClassLoader libraries = new URLClassLoader(classpath.collect { it.toUri().toURL() } as URL[], GraphQLApiVisitorSpec.classLoader)
        Class<?> type = new ClassLoader(libraries) {
            Class<?> define() {
                return defineClass(null, bytes, 0, bytes.length)
            }
        }.define()
        lastModuleClass = type
        return type.getAnnotation(GraphQLModule)
    }

    void "an annotation of a @GraphQLApi class does not change what the results of its methods map to: #annotation"() {
        given:
        schema('''
            scalar Date
            type Query { ''' + field + ''' }
            ''')

        when:
        Throwable failure = null
        try {
            buildBeanDefinition('test.Api', """
                package test;

                import io.micronaut.graphql.annotation.*;
                import org.jspecify.annotations.Nullable;

                class Page {}

                ${annotation}
                @GraphQLApi
                class Api {
                    @Query
                    ${method}
                }
                """)
        } catch (RuntimeException e) {
            failure = e
        }

        then:
        message == null ? failure == null : failure?.message?.contains(message)

        where:
        annotation              | field          | method                          | message
        '@GraphQLScalar("Url")' | 'day: Date'    | 'int day() { return 0; }'       | 'The field Query.day has the type Date in the schema, which int does not map to'
        '@GraphQLId'            | 'page: ID'     | 'Page page() { return null; }'  | 'The field Query.page has the type ID in the schema, which test.Page does not map to'
        '@Nullable'             | 'count: Int!'  | 'int count() { return 0; }'     | null
        '@Nullable'             | 'name: String!' | 'String name() { return ""; }' | null
    }

    /**
     * The class that {@link #module} last defined.
     */
    private Class<?> lastModuleClass

    /**
     * @return the bound properties of a kind, {@code field} or {@code input}, that the class the
     * processor generates for the module that the source compiles to lists
     */
    private List<String> moduleIndex(String kind, String source) {
        GeneratedGraphQLModule generated = GeneratedModules.load(newJavaParser().generate('test.Api', source))
        return (kind == "field" ? generated.fieldProperties() : generated.inputProperties()).toList()
    }

    void "the generated module classes do not depend on the order in which the compiler visits the API classes"() {
        given:
        schema('''
            type Query { genre: Genre shelf: Shelf }
            type Mutation { rename(title: String!): String }
            enum Genre { NOVEL HISTORY }
            enum Shelf { TOP BOTTOM }
            ''')
        String header = '''
            package test;

            import io.micronaut.graphql.annotation.*;

            enum JavaGenre { @GraphQLName("NOVEL") FICTION, HISTORY }

            enum JavaShelf { @GraphQLName("TOP") UPPER, BOTTOM }
            '''
        String genres = '''
            @GraphQLApi
            class GenreApi {
                @Query
                JavaGenre genre() { return null; }

                @Mutation
                String rename(String title) { return title; }
            }
            '''
        String shelves = '''
            @GraphQLApi
            class ShelfApi {
                @Query
                JavaShelf shelf() { return null; }
            }
            '''

        when:
        Map<String, String> first = generatedModuleClasses(newJavaParser().generate('test.GenreApi', header + genres + shelves))
        Map<String, String> second = generatedModuleClasses(newJavaParser().generate('test.GenreApi', header + shelves + genres))

        then:
        !first.isEmpty()
        first == second
    }

    void "an annotation of a precompiled generic record is not one of its components: #page"() {
        given:
        schema('''
            type Query { page: BookPage }
            type BookPage { items: [Book!]! total: Int! }
            type Book { title: String! }
            ''')

        when:
        BeanDefinition<?> definition = build("""
            @Query
            io.micronaut.graphql.processor.NamedPages.${page}<Book> page() { return null; }
            """)

        then:
        definition != null

        where:
        page << ["NamedPage", "NamedPageAndComponent", "NullablePage"]
    }

    void "a nullable annotation of a @GraphQLApi class does not make the results of its methods nullable"() {
        given:
        schema('type Query { count: Int! name: String! }')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.Api', '''
            package test;

            import io.micronaut.graphql.annotation.*;
            import org.jspecify.annotations.Nullable;

            @Nullable
            @GraphQLApi
            class Api {
                @Query
                int count() { return 0; }

                @Query
                String name() { return ""; }
            }
            ''')

        then:
        definition != null
    }

    /**
     * @return the classes generated for the module of a compilation, by name, as hexadecimal bytes
     */
    private static Map<String, String> generatedModuleClasses(Iterable<? extends JavaFileObject> files) {
        String prefix = "mem:///CLASS_OUTPUT/io/micronaut/graphql/generated/" + GeneratedModuleWriter.CLASS_PREFIX
        Map<String, String> classes = new TreeMap<>()
        for (JavaFileObject file : files) {
            String uri = file.toUri().toString()
            if (uri.startsWith(prefix) && uri.endsWith(".class")) {
                classes[uri] = file.openInputStream().withCloseable { it.readAllBytes() }.encodeHex().toString()
            }
        }
        return classes
    }

    /**
     * @return a module with a resolver method, and types to declare wildcards of
     */
    private static String wildcards(String method) {
        return """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;
            import java.util.Optional;

            enum Genre { @GraphQLName("FICTION") NOVEL, HISTORY }

            enum Short { FICTION }

            interface HasGenre {
                Genre getGenre();
            }

            @Introspected
            class Titled implements HasGenre {
                public Genre getGenre() { return null; }
            }

            @Introspected
            class TitledInput {
                private Genre genre;
                public Genre getGenre() { return genre; }
                public void setGenre(Genre genre) { this.genre = genre; }
            }

            @Introspected
            record Label(Genre genre) {}

            @Introspected
            class Tree {
                public List<? extends Tree> getChildren() { return null; }
            }

            @Introspected
            record Box<T>(T value) {}

            @Introspected
            record Wildcards<T>(List<? extends T> values) {}

            @GraphQLApi
            class Api {
                @Query
                ${method}
            }
            """
    }

    private static final String RENAMED_SCHEMA = '''
            type Query { search: [Node!]! }
            interface Node { id: ID! }
            type Book implements Node { id: ID! title: String! }
            '''

    private static final String RENAMED_TYPES = '''
            interface Node { String id(); }

            @io.micronaut.core.annotation.Introspected
            @io.micronaut.graphql.annotation.GraphQLName("Book")
            record BookImpl(String id) implements Node {}
            '''

    private static final String RENAMED_API = '''
            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
                @io.micronaut.graphql.annotation.Query
                java.util.List<Node> search() { return java.util.List.of(); }
            }
            '''

    private void schema(String sdl) {
        Files.writeString(schemaDir.resolve("schema.graphqls"), sdl)
    }

    private BeanDefinition<?> build(String resolvers) {
        buildBeanDefinition('test.Api', TYPES + '''
            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
            ''' + annotated(resolvers) + '''
            }
            ''')
    }

    private static String annotated(String resolvers) {
        resolvers.replace('@Query', '@io.micronaut.graphql.annotation.Query')
                .replace('@Mutation', '@io.micronaut.graphql.annotation.Mutation')
                .replace('@Subscription', '@io.micronaut.graphql.annotation.Subscription')
                .replace('@Field', '@io.micronaut.graphql.annotation.Field')
                .replace('@Source', '@io.micronaut.graphql.annotation.Source')
                .replace('@Batched', '@io.micronaut.graphql.annotation.Batched')
    }

    /**
     * @return a module whose field Book.item is read from the getter of its name, of type Part, or
     * from the getter renamed for it, of type Whole, each of which has a renamed getter to warn about
     */
    private static String renamedItem(String partMembers, String wholeMembers, String methods) {
        return """
            package test;

            import io.micronaut.graphql.annotation.*;

            class Part {
                @GraphQLName("size")
                public Integer getCount() { return null; }
                ${partMembers}
            }

            class Whole {
                @GraphQLName("size")
                public Integer getAmount() { return null; }
                ${wholeMembers}
            }

            class Book {
                public Part getItem() { return null; }

                @GraphQLName("item")
                public Whole getWhole() { return null; }
            }

            @GraphQLApi
            class Api {
                @Query
                Book book() { return null; }

                ${methods}
            }
            """
    }

    /**
     * @return the diagnostics of some kinds that the last compilation gave, up to their first comma
     */
    private List<String> diagnostics(Diagnostic.Kind... kinds) {
        return lastParser.diagnosticCollector.diagnostics
                .findAll { it.kind in kinds }
                .collect { it.getMessage(Locale.ROOT).tokenize(",")[0] }
    }

    /**
     * @return the warnings of the last compilation
     */
    private List<String> warnings() {
        return lastParser.diagnosticCollector.diagnostics
                .findAll { it.kind == Diagnostic.Kind.WARNING || it.kind == Diagnostic.Kind.MANDATORY_WARNING }
                .collect { it.getMessage(Locale.ROOT) }
    }

    @Override
    protected JavaParser newJavaParser() {
        List<Processor> extra = extraProcessors
        Map<String, String> processorOptions = new LinkedHashMap<>(options)
        List<Path> libraries = new ArrayList<>(classpath)
        lastParser = new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> compilerOptions = new LinkedHashSet<>(super.getCompilerOptions())
                processorOptions.each { name, value -> compilerOptions << ("-A" + name + "=" + value).toString() }
                if (libraries) {
                    compilerOptions << "-classpath"
                    compilerOptions << ([System.getProperty("java.class.path")] + libraries*.toString()).join(File.pathSeparator)
                }
                return compilerOptions
            }

            @Override
            protected List<Processor> getAnnotationProcessors() {
                List<Processor> processors = super.getAnnotationProcessors()
                processors.addAll(extra)
                return processors
            }
        }
        return lastParser
    }

    /**
     * Generates the record test.Shelf in the first round, as a second annotation processor of the
     * compilation would.
     */
    @SupportedAnnotationTypes("*")
    static class ShelfGenerator extends AbstractProcessor {

        private boolean generated

        @Override
        SourceVersion getSupportedSourceVersion() {
            return SourceVersion.latestSupported()
        }

        @Override
        boolean process(Set<? extends TypeElement> annotations, RoundEnvironment roundEnv) {
            if (!generated) {
                generated = true
                processingEnv.filer.createSourceFile("test.Shelf").openWriter().withCloseable {
                    it.write("package test; @io.micronaut.core.annotation.Introspected public record Shelf(String name) {}")
                }
            }
            return false
        }
    }
}
