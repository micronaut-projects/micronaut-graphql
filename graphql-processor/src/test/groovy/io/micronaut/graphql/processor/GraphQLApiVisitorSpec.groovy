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

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.graphql.annotation.Field
import io.micronaut.inject.BeanDefinition
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

class GraphQLApiVisitorSpec extends AbstractTypeElementSpec {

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

    void setup() {
        System.setProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION, schemaDir.toString())
    }

    void cleanup() {
        System.clearProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION)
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

    void "the property each field is read from is indexed for each class of its type, but for a field a resolver resolves"() {
        given:
        schema('''
            type Query { paint: Paint otherPaint: Paint }
            type Paint { shade: String tone: String name: String }
            ''')

        when:
        String index = buildAndReadResourceAsString("META-INF/micronaut/graphql/field-properties", '''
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
        index.readLines() == ["test.Paint#shade=color", "test.Paint#tone=tint", "test.OtherPaint#shade=shade", "test.OtherPaint#tone=tint"]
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
        String index = buildAndReadResourceAsString("META-INF/micronaut/graphql/input-properties", '''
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
        String index = buildAndReadResourceAsString("META-INF/micronaut/graphql/input-properties", '''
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
        index.readLines() == ["PaintInput|test.Paint#shade=color", "PaintInput|test.Paint#finish=finish"]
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
        String index = buildAndReadResourceAsString("META-INF/micronaut/graphql/input-properties", '''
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
        index.readLines() == ["FirstInput|test.Filter#shade=color", "SecondInput|test.Filter#shade=color"]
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
        "a list mismatch"                  | SCHEMA                                                  | RESOLVERS.replace("java.util.List<Book> books", "Book books")    | "The field Query.books is a list in the schema, but test.Book is not a collection"
        "a primitive nullable argument"    | SCHEMA                                                  | RESOLVERS.replace("@Nullable Integer first", "int first")        | "The argument Query.books(first) is nullable in the schema, but bound to the primitive type int"
        "a field with no resolver"         | SCHEMA.replace("author: String!", "author: String!\n isbn: String!") | RESOLVERS                                       | "No resolver method or property resolves the field Book.isbn: test.Book has no property isbn"
        "a root field with no resolver"    | SCHEMA.replace("book(id: ID!): Book", "book(id: ID!): Book\n count: Int!") | RESOLVERS                                 | "No resolver method resolves the field Query.count. Add a @Query method named count"
        "a scalar mismatch"                | SCHEMA.replace("title: String!\n            genre", "title: Int!\n            genre") | RESOLVERS                          | "The field Book.title has the type Int in the schema, which java.lang.String does not map to"
        "a schema enum value missing"      | SCHEMA.replace("FICTION HISTORY", "FICTION HISTORY POETRY") | RESOLVERS                                                    | "The enum Genre has the value POETRY, which test.Genre has no constant for"
        "a Java enum constant missing"     | SCHEMA.replace("FICTION HISTORY", "FICTION")            | RESOLVERS                                                        | "The constant HISTORY of test.Genre is not a value of the enum Genre"
        "an input field missing"           | SCHEMA.replace("genre: Genre! }", "genre: Genre! isbn: String }") | RESOLVERS                                              | "The input type BookInput has the field isbn, but test.BookInput has no constructor parameter or writable property named isbn"
        "an invalid schema"                | SCHEMA + "type Broken { field: Missing }"               | RESOLVERS                                                        | "The GraphQL schema is invalid"
        "a nullable list element"          | SCHEMA                                                  | RESOLVERS.replace("java.util.List<Book> books", "java.util.List<@Nullable Book> books") | "The field Query.books element is non-null in the schema, but test.Book is declared nullable"
        "a list for a built-in scalar"     | SCHEMA                                                  | RESOLVERS.replace('String author(@Source Book book) { return "x"; }', 'java.util.List<String> author(@Source Book book) { return null; }') | "The field Book.author is not a list in the schema, but java.util.List is a collection"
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
    }

    void "#description is rejected without a schema"() {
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
        "a batched sorted set source"   | '@Field @Batched java.util.Map<Book, String> author(@Source java.util.SortedSet<Book> books) { return null; }' | "they are given as: a java.util.LinkedHashSet, which java.util.SortedSet is not"
        "a batched array list source"   | '@Field @Batched java.util.Map<Book, String> author(@Source java.util.ArrayList<Book> books) { return null; }' | "they are given as: a java.util.List, which java.util.ArrayList is not"
        "a batch map keyed by another type" | '@Field @Batched java.util.Map<String, String> author(@Source java.util.List<Book> books) { return null; }' | "must key it by the objects of its @Source parameter: a test.Book is not a java.lang.String"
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
        def config = files.find { it.toUri().toString().endsWith("META-INF/" + GraphQLApiVisitor.INPUTS_REFLECT_CONFIG) }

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

    /**
     * Compiles with dependencies on the classpath, in order, whose Java enums bind the given values.
     */
    private <T> T withEnumLibraries(List<List<String>> libraries, Closure<T> build) {
        List<Path> paths = libraries.collect { lines ->
            Path library = Files.createTempDirectory(libraryDir, "graphql-library")
            Files.createDirectories(library.resolve("META-INF/micronaut/graphql"))
            Files.writeString(library.resolve("META-INF/micronaut/graphql/enum-values"), lines.join("\n") + "\n")
            library
        }
        String classPath = System.getProperty("java.class.path")
        // the test compiler has no -classpath option, so javac reads this property
        System.setProperty("java.class.path", ([classPath] + paths*.toString()).join(File.pathSeparator))
        try {
            return build.call()
        } finally {
            System.setProperty("java.class.path", classPath)
        }
    }

    private void schema(String sdl) {
        Files.writeString(schemaDir.resolve("schema.graphqls"), sdl)
    }

    private BeanDefinition<?> build(String resolvers) {
        buildBeanDefinition('test.Api', TYPES + '''
            @io.micronaut.graphql.annotation.GraphQLApi
            class Api {
            ''' + resolvers.replace('@Query', '@io.micronaut.graphql.annotation.Query')
                .replace('@Mutation', '@io.micronaut.graphql.annotation.Mutation')
                .replace('@Subscription', '@io.micronaut.graphql.annotation.Subscription')
                .replace('@Field', '@io.micronaut.graphql.annotation.Field')
                .replace('@Source', '@io.micronaut.graphql.annotation.Source')
                .replace('@Batched', '@io.micronaut.graphql.annotation.Batched') + '''
            }
            ''')
    }
}
