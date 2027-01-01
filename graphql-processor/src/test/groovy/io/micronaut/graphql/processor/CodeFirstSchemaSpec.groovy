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

import graphql.GraphQL
import graphql.language.AstPrinter
import graphql.language.Document
import graphql.language.StringValue
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.context.ApplicationContext
import io.micronaut.core.io.service.SoftServiceLoader
import io.micronaut.graphql.binding.GeneratedGraphQLModule
import spock.lang.TempDir

import javax.tools.Diagnostic
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class CodeFirstSchemaSpec extends AbstractTypeElementSpec {

    /**
     * The schema that a code-first dependency generated, as the processor writes it.
     */
    static final String GENERATED = "META-INF/micronaut/graphql/generated/dependency/schema.graphqls"

    /**
     * The annotation processor options of the compilation.
     */
    Map<String, String> options = [:]

    /**
     * The directories the compilations have on their classpath, besides that of the test.
     */
    List<Path> classpath = []

    @TempDir
    Path libraryDir

    /**
     * The parser of the last compilation, whose diagnostics hold its warnings.
     */
    JavaParser lastParser

    void setup() {
        // no SDL files, so the schema is generated
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
    }

    void "an application starts, and has the descriptions of its sources, when they have another encoding than UTF-8"() {
        given:
        Path module = Files.createDirectory(libraryDir.resolve("latin1"))
        Path source = Files.write(module.resolve("Api.java"), '''
            package latin1;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class Api {
                @Query
                @GraphQLDescription("Zählt die Bücher")
                public int count() { return 1; }
            }
            '''.getBytes(StandardCharsets.ISO_8859_1))
        Path classes = Files.createDirectory(module.resolve("classes"))

        when:
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:full", "-encoding", "ISO-8859-1", "-d", classes.toString(),
                "-classpath", System.getProperty("java.class.path"), "-A" + SchemaFiles.MODE_OPTION + "=" + SchemaFiles.CODE_FIRST, source.toString())

        then:
        result == 0

        when: "the application compares the generated schema with the hash of the one that was compiled"
        URLClassLoader loader = new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).start()
        GraphQL graphQL = context.getBean(GraphQL)

        then:
        graphQL.graphQLSchema.queryType.getFieldDefinition("count").description == "Zählt die Bücher"

        cleanup:
        context?.close()
        loader?.close()
    }

    void "a module that is code-first as it has no SDL file records the directory where its first one would be read"() {
        given: "a project, by whose build directory the processor finds the default schema directory"
        Path project = Files.createDirectory(libraryDir.resolve("without-sdl"))
        Path source = Files.writeString(project.resolve("Api.java"), '''
            package test;

            @io.micronaut.graphql.annotation.GraphQLApi
            public class Api {
                @io.micronaut.graphql.annotation.Query
                public int count() { return 1; }
            }
            ''')
        Path classes = Files.createDirectories(project.resolve("build/classes"))

        when:
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:full", "-d", classes.toString(),
                "-classpath", System.getProperty("java.class.path"), source.toString())

        then:
        result == 0

        when:
        URLClassLoader loader = new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
        GeneratedGraphQLModule module = SoftServiceLoader.load(GeneratedGraphQLModule, loader).collectAll().find { it.class.classLoader == loader }

        then:
        module.files().length == 1
        module.files()[0].startsWith("META-INF/micronaut/graphql/generated/")
        module.root() == "graphql"

        cleanup:
        loader?.close()
    }

    void "the schema is generated from the resolver methods and the types they reach"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;
            import org.jspecify.annotations.Nullable;
            import java.math.BigDecimal;
            import java.time.LocalDate;
            import java.util.List;
            import java.util.Optional;
            import java.util.concurrent.CompletionStage;
            import org.reactivestreams.Publisher;

            @GraphQLDescription("The genre of a book")
            enum Genre { FICTION, @Deprecated HISTORY, @GraphQLName("SCIENCE_FICTION") SCIFI }

            @Introspected
            @GraphQLDescription("A published book")
            record Book(@GraphQLId @NonNull String id, @NonNull String title, int pages, @Nullable Genre genre,
                        @NonNull List<@NonNull String> tags, LocalDate published, BigDecimal price, long sold,
                        @GraphQLIgnore String secret) {}

            @Introspected
            record Author(@NonNull String name) {}

            @Introspected
            record BookInput(@NonNull @GraphQLDescription("The title") String title, Genre genre, @Nullable Integer pages) {}

            sealed interface SearchResult permits Book2, Magazine {}

            @Introspected
            record Book2(@NonNull String title) implements SearchResult {}

            @Introspected
            record Magazine(@NonNull String issue) implements SearchResult {}

            @GraphQLApi
            class Api {
                @Query
                @GraphQLDescription("Lists the books")
                @NonNull List<@NonNull Book> books(@Nullable Integer first, @Nullable Genre genre) { return List.of(); }

                @Query
                Optional<Book> book(@GraphQLId @NonNull String id) { return Optional.empty(); }

                @Query
                @NonNull Connection<Book> bookPage(int first, @Nullable String after) { return Connection.empty(); }

                @Query
                List<SearchResult> search(@NonNull String text) { return List.of(); }

                @Mutation
                CompletionStage<@NonNull Book> addBook(@NonNull BookInput input) { return null; }

                @Subscription
                Publisher<@NonNull Book> bookAdded() { return null; }

                @Field
                @NonNull Author author(@Source Book book) { return new Author("x"); }
            }
            ''')

        then:
        sdl.contains('''type Query {
  book(id: ID!): Book
  bookPage(first: Int!, after: String): BookConnection!
  "Lists the books"
  books(first: Int, genre: Genre): [Book!]!
  search(text: String!): [SearchResult]
}''')
        sdl.contains('''type Mutation {
  addBook(input: BookInput!): Book!
}''')
        sdl.contains('''type Subscription {
  bookAdded: Book!
}''')
        sdl.contains('''"A published book"
type Book {
  id: ID!
  title: String!
  pages: Int!
  genre: Genre
  tags: [String!]!
  published: Date
  price: BigDecimal
  sold: Long!
  author: Author!
}''')
        !sdl.contains("secret")
        sdl.contains('''"The genre of a book"
enum Genre {
  FICTION
  HISTORY @deprecated
  SCIENCE_FICTION
}''')
        sdl.contains('''input BookInput {
  "The title"
  title: String!
  genre: Genre
  pages: Int
}''')
        sdl.contains('union SearchResult = Book2 | Magazine')
        sdl.contains('''type BookConnection {
  edges: [BookEdge!]!
  pageInfo: PageInfo!
}''')
        sdl.contains('''type BookEdge {
  node: Book!
  cursor: String!
}''')
        sdl.contains('type PageInfo {')
        sdl.contains('scalar BigDecimal')
        sdl.contains('scalar Date')
        sdl.contains('scalar Long')

        and: "the generated schema is valid"
        new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING)
    }

    void "the class generated for the module lists the object type of each class the schema has an object type of"() {
        when:
        def files = newJavaParser().generate('test.Api', '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;
            import java.util.List;

            @Introspected
            record Book(String title, Writer writer) {}

            @Introspected
            @GraphQLName("Author")
            record Writer(String name) {}

            sealed interface SearchResult permits Article, Library.Shelf {}

            @Introspected
            record Article(String headline) implements SearchResult {}

            final class Library {
                @Introspected
                @GraphQLName("Shelf")
                record Shelf(String label) implements SearchResult {}
            }

            sealed interface Node permits Person, Robot {
                String id();
            }

            @Introspected
            record Person(String id, String name) implements Node {}

            @Introspected
            @GraphQLName("Android")
            record Robot(String id, int model) implements Node {}

            @GraphQLApi
            class Api {
                @Query
                List<Book> books() { return List.of(); }

                @Query
                List<SearchResult> search(String text) { return List.of(); }

                @Query
                Node node(String id) { return null; }

                @Query
                Connection<Book> bookPage(int first) { return null; }
            }
            ''')
        GeneratedGraphQLModule module = GeneratedModules.load(files)

        then: "the classes are named as Class.getName() names them, a nested class with a dollar sign"
        module.typeNames().toList() == [
                "io.micronaut.graphql.pagination.PageInfo=PageInfo",
                "test.Article=Article",
                "test.Book=Book",
                "test.Library\$Shelf=Shelf",
                "test.Person=Person",
                "test.Robot=Android",
                "test.Writer=Author"]

        and: "the generic classes of the connections, whose values have a type of each node type, are not listed"
        module.typeNames().every { !it.startsWith("io.micronaut.graphql.pagination.Connection=") && !it.startsWith("io.micronaut.graphql.pagination.Edge=") }
    }

    void "a sealed type with properties becomes an interface that its subtypes implement"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;

            @Introspected
            sealed abstract class Node permits Person, Robot {
                @NonNull public String getId() { return "1"; }
            }

            @Introspected
            final class Person extends Node {
                public String getName() { return "n"; }
            }

            @Introspected
            final class Robot extends Node {
                public int getModel() { return 1; }
            }

            @GraphQLApi
            class Api {
                @Query
                List<Node> nodes() { return List.of(); }
            }
            ''')

        then:
        sdl.contains('''interface Node {
  id: String!
}''')
        sdl.contains('type Person implements Node {')
        sdl.contains('type Robot implements Node {')
        new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING)
    }

    void "#description fails the build"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;
            import java.util.Map;

            record Plain(String name) {}

            @Introspected
            record Named(String name) {}

            @Introspected
            @GraphQLName("Named")
            record Other(String other) {}

            interface Open { String getName(); }

            @GraphQLApi
            class Api {
                ''' + resolver + '''
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                      | resolver                                                              | message
        "a type that is not introspected" | '@Query Plain plain() { return null; }'                              | "has the type test.Plain, whose properties are read through bean introspection, but it is not annotated with @Introspected"
        "a map result"                   | '@Query Map<String, String> map() { return null; }'                  | "The field Query.map is a Map, which has no GraphQL type"
        "an untyped result"              | '@Query Object any() { return null; }'                               | "java.lang.Object stands for any value"
        "an interface that is not sealed" | '@Query Open open() { return null; }'                               | "which is not sealed, so the classes that implement it cannot be known"
        "two types with one name"        | '@Query Named named() { return null; }\n@Query Other other() { return null; }' | "to the GraphQL type Named, which the class test.Named already maps to"
        "no query"                       | '@Mutation String change() { return ""; }'                           | "A schema needs a query type, but no @Query method was found"
        "a void result"                  | '@Mutation void change() { }\n@Query String q() { return ""; }'      | "The field Mutation.change has no value"
        "an interface argument"          | '@Query String find(Open open) { return ""; }'                       | "An input must be a concrete class or record"
        "a default value with more SDL"  | '@Query String find(@Argument(defaultValue = "1) @deprecated(reason: \\"x\\"") int n) { return ""; }' | "The default value of the argument n of Query.find is not a GraphQL value"
        "a default value and another"    | '@Query String find(@Argument(defaultValue = "1 2") int n) { return ""; }' | "The default value of the argument n of Query.find is not a GraphQL value"
        "a variable as a default value"  | '@Query String find(@Argument(defaultValue = "$n") int n) { return ""; }' | 'The default value of the argument n of Query.find is not a GraphQL value: $n'
        "an array of single values later" | '@Query reactor.core.publisher.Mono<String>[] titles() { return null; }' | "The field Query.titles element has the type reactor.core.publisher.Mono, which is not sealed"
    }

    void "a default value is printed as the GraphQL value it parses to"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import java.util.List;

            @GraphQLApi
            class Api {
                @Query
                String find(@Argument(defaultValue = "  [ 1,2 ]  ") List<Integer> ids, @Argument(defaultValue = "\\"a\\\\\\"b\\"") String text) { return ""; }
            }
            ''')

        then:
        def find = new SchemaParser().parse(sdl).getType('Query').get().fieldDefinitions.find { it.name == 'find' }
        find.inputValueDefinitions*.name == ['ids', 'text']
        AstPrinter.printAst(find.inputValueDefinitions[0].defaultValue) == '[1, 2]'
        (find.inputValueDefinitions[1].defaultValue as StringValue).value == 'a"b'
    }

    static final String BINDABLE_DEFAULTS = '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.core.bind.annotation.Bindable;
            import io.micronaut.graphql.annotation.*;
            import java.time.LocalDate;

            enum Genre { FICTION, @GraphQLName("SCIENCE_FICTION") SCIFI }

            @Introspected
            record Search(@Bindable(defaultValue = "Dune") @NonNull String title, @Bindable(defaultValue = " 10 ") int limit,
                          @Bindable(defaultValue = "SCIFI") Genre genre, @Bindable(defaultValue = "2020-01-31") LocalDate since,
                          @NonNull String text, @Argument(defaultValue = "3") int depth) {}

            @Introspected
            class Filter {
                @Bindable(defaultValue = "a \\"b\\"")
                private String title;
                private int limit;
                private Genre genre;
                private LocalDate since;
                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
                public int getLimit() { return limit; }
                @Bindable(defaultValue = "3")
                public void setLimit(int limit) { this.limit = limit; }
                public Genre getGenre() { return genre; }
                public void setGenre(@Bindable(defaultValue = "FICTION") Genre genre) { this.genre = genre; }
                public LocalDate getSince() { return since; }
                public void setSince(LocalDate since) { this.since = since; }
            }

            @GraphQLApi
            class Api {
                @Query
                String search(Search search) { return ""; }

                @Query
                Filter filter(Filter filter) { return filter; }
            }
            '''

    void "@Bindable(defaultValue) gives an input field its default value, of the GraphQL type of the field, and makes it nullable"() {
        when:
        TypeDefinitionRegistry registry = new SchemaParser().parse(generate(BINDABLE_DEFAULTS))

        then: "on a record component: a string, an int, an enum constant, named as in the schema, and a date"
        inputField(registry, "SearchInput", "title") == 'title: String = "Dune"'
        inputField(registry, "SearchInput", "limit") == 'limit: Int = 10'
        inputField(registry, "SearchInput", "genre") == 'genre: Genre = SCIENCE_FICTION'
        inputField(registry, "SearchInput", "since") == 'since: Date = "2020-01-31"'
        inputField(registry, "SearchInput", "text") == 'text: String!'

        and: "@Argument, which binds arguments, gives an input field no default value"
        inputField(registry, "SearchInput", "depth") == 'depth: Int!'

        and: "on a field, a setter and the parameter of a setter"
        inputField(registry, "FilterInput", "title") == 'title: String = "a \\"b\\""'
        inputField(registry, "FilterInput", "limit") == 'limit: Int = 3'
        inputField(registry, "FilterInput", "genre") == 'genre: Genre = FICTION'
        inputField(registry, "FilterInput", "since") == 'since: Date'

        and: "the object type keeps its non-null fields"
        def filter = registry.getType("Filter", graphql.language.ObjectTypeDefinition).orElseThrow()
        AstPrinter.printAst(filter.fieldDefinitions.find { it.name == "limit" }.type) == 'Int!'
    }

    void "@Bindable(defaultValue) works on a temporal input field whose built-in scalar the build renames"() {
        given:
        options[GraphQLApiVisitor.SCALARS_OPTION] = "java.time.LocalDate=LocalDate"

        when:
        TypeDefinitionRegistry registry = new SchemaParser().parse(generate(BINDABLE_DEFAULTS))

        then:
        inputField(registry, "SearchInput", "since") == 'since: LocalDate = "2020-01-31"'
    }

    void "a default value of @Bindable that is not valid for the type of the input field fails the build: #description"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.bind.annotation.Bindable;
            import io.micronaut.graphql.annotation.*;
            import java.time.LocalDate;
            import java.util.List;

            enum Genre { FICTION, HISTORY }

            @Introspected
            record Tag(String label) {}

            @Introspected
            record Search(@Bindable(defaultValue = "''' + value + '''") ''' + type + ''' value) {}

            @GraphQLApi
            class Api {
                @Query
                String search(Search search) { return ""; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('The default value "' + value + '" of @Bindable on value is not valid for the input field SearchInput.value of type ' + message)

        where:
        description           | type           | value        | message
        "not an integer"      | "int"          | "ten"        | "Int!: not an integer"
        "out of range"        | "int"          | "3000000000" | "Int!: out of the range of a int"
        "not a number"        | "Double"       | "1,5"        | "Float: not a number"
        "not a boolean"       | "boolean"      | "yes"        | "Boolean!: not true or false"
        "not a constant"      | "Genre"        | "SCIFI"      | "Genre: not a constant of test.Genre, whose constants are FICTION, HISTORY"
        "not a date"          | "LocalDate"    | "2020-13-01" | "Date: not a java.time.LocalDate"
        "a time without its offset" | "java.time.OffsetTime" | "10:15" | "Time: not a java.time.OffsetTime"
        "a time with an offset" | "java.time.LocalTime" | "10:15Z" | "Time: not a java.time.LocalTime"
        "not one character"   | "char"         | "ab"         | "String!: not one character for a char"
        "a list"              | "List<String>" | "a"          | "[String]: a list has no default value from @Bindable"
        "an input object"     | "Tag"          | "a"          | "TagInput: the type TagInput has no default value from @Bindable"
    }

    void "a name that is not a valid GraphQL name fails the build"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Book(@GraphQLName("book-title") String title) {}

            @GraphQLApi
            class Api {
                @Query
                Book book() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.find(~/META-INF\/micronaut\/graphql\/generated\/([^\/]+)\/schema\.graphqls:\d+:\d+: The GraphQL schema file META-INF\/micronaut\/graphql\/generated\/\1\/schema\.graphqls is invalid: Invalid syntax/)
    }

    void "the GraphQL annotations of a primary constructor parameter apply to the property of the same name"() {
        when: 'a class compiled as kapt compiles a Kotlin data class, whose annotations are on the constructor parameters'
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            /**
             * A book.
             *
             * @param title the documented title
             * @param isbn  the ISBN
             */
            @Introspected
            final class Book {
                private final String id;
                private final String title;
                private final String isbn;

                public Book(@GraphQLId String id, @GraphQLName("name") @GraphQLDescription("The title") String title, String isbn) {
                    this.id = id;
                    this.title = title;
                    this.isbn = isbn;
                }

                public String getId() { return id; }
                public String getTitle() { return title; }
                public String getIsbn() { return isbn; }
            }

            @GraphQLApi
            class Api {
                @Query
                Book book() { return null; }
            }
            ''')

        then: "the @GraphQLDescription of the parameter takes precedence over the comment of the class, as on the property"
        sdl.contains("\"A book.\"\ntype Book {\n  id: ID\n  \"The title\"\n  name: String\n  \"the ISBN\"\n  isbn: String\n}")
    }

    void "a description is written so that no text in it can end it or add to the schema"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                @GraphQLDescription("ends \\"\\"\\" type Hack { x: Int } \\"\\"\\" here \\\\ and\\nnext")
                Kind find(@GraphQLDescription("an \\"argument\\"") Filter filter) { return null; }
            }

            @Introspected
            @GraphQLDescription("a \\"\\"\\" type")
            record Filter(@GraphQLDescription("a \\"\\"\\" field") String text) {}

            enum Kind { @GraphQLDescription("a \\"\\"\\" value") ONE }
            ''')
        def registry = new SchemaParser().parse(sdl)
        def find = registry.getType("Query").get().fieldDefinitions.find { it.name == "find" }
        def filter = registry.getType("FilterInput").get()

        then: "the schema parses back to the same descriptions, and to nothing more"
        !registry.getType("Hack").present
        find.description.content == 'ends """ type Hack { x: Int } """ here \\ and\nnext'
        find.inputValueDefinitions[0].description.content == 'an "argument"'
        filter.description.content == 'a """ type'
        filter.inputValueDefinitions[0].description.content == 'a """ field'
        registry.getType("Kind").get().enumValueDefinitions[0].description.content == 'a """ value'
    }

    void "the arguments of a field with a description, or with a described argument, are laid out like any other field's"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                @GraphQLDescription("Finds a book")
                String find(@GraphQLDescription("The title") String title, int limit) { return null; }

                @Query
                @Deprecated
                String lookup(String isbn, @GraphQLDescription("The edition") int edition) { return null; }

                @Query
                @GraphQLDescription("Counts the books")
                int count(String author) { return 0; }
            }
            ''')

        then:
        sdl.contains('''type Query {
  "Counts the books"
  count(author: String): Int!
  "Finds a book"
  find(
    "The title"
    title: String
    limit: Int!
  ): String
  lookup(
    isbn: String
    "The edition"
    edition: Int!
  ): String @deprecated
}''')

        and: "the schema parses back to the same fields"
        def query = new SchemaParser().parse(sdl).getType("Query").get()
        query.fieldDefinitions*.name == ["count", "find", "lookup"]
        query.fieldDefinitions[1].inputValueDefinitions*.description*.content == ["The title", null]
        query.fieldDefinitions[2].inputValueDefinitions*.description*.content == [null, "The edition"]
        query.fieldDefinitions[2].directives*.name == ["deprecated"]
        query.fieldDefinitions[0].description.content == "Counts the books"
    }

    void "the arguments of a field are each on a line of their own when one of them has a description"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Nullable;
            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                String day(@GraphQLDescription("The date") @Nullable String date, @Nullable @GraphQLDescription("Line one\\nline two") String zone) { return null; }

                @Query
                @GraphQLDescription("The week")
                @Deprecated
                String week(@Nullable String date) { return null; }

                @Query
                String year(@Nullable String date, int offset) { return null; }
            }
            ''')

        then: "each argument is indented below the field, and a field without described arguments, described or not, keeps them on its line"
        sdl.contains('''type Query {
  day(
    "The date"
    date: String
    """
    Line one
    line two
    """
    zone: String
  ): String
  "The week"
  week(date: String): String @deprecated
  year(date: String, offset: Int!): String
}''')
        new SchemaParser().parse(sdl).getType("Query").get().fieldDefinitions*.name == ["day", "week", "year"]
    }

    void "an output class whose fields are all invalid is not also reported as one without fields: #description"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            ''' + type + '''

            @GraphQLApi
            class Api {
                @Query
                Book book() { return null; }

                ''' + method + '''
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('The field Book.page has no GraphQL type: java.lang.Object stands for any value')
        !e.message.contains('has no readable properties and no @Field methods')

        where:
        description     | type                                                       | method
        "a component"   | 'record Book(Object page) {}'                              | ''
        "a property"    | 'class Book { public Object getPage() { return null; } }'  | ''
        "a @Field"      | 'record Book() {}'                                         | '@Field Object page(@Source Book book) { return null; }'
    }

    void "an output class without fields fails the build: #description"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            ''' + type + '''

            @GraphQLApi
            class Api {
                @Query
                Book book() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('test.Book has no readable properties and no @Field methods, so the GraphQL type Book would have no fields')

        where:
        description             | type
        "no component"          | 'record Book() {}'
        "a write-only property" | 'class Book { public void setPage(int page) {} }'
        "an ignored property"   | 'class Book { @GraphQLIgnore public Object getPage() { return null; } }'
    }

    void "an input class whose fields are all invalid is not also reported as one without fields: #description"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.bind.annotation.Bindable;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            ''' + type + '''

            @GraphQLApi
            class Api {
                @Query
                String search(Search search) { return ""; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)
        !e.message.contains('has no constructor parameters or writable properties')

        where:
        description                                | type                                                                      | message
        "the default value of a component"         | 'record Search(@Bindable(defaultValue = "five") int page) {}'             | 'The default value "five" of @Bindable on page is not valid for the input field SearchInput.page'
        "the default value of a property"          | 'class Search { @Bindable(defaultValue = "five") private int page; public int getPage() { return page; } public void setPage(int page) { this.page = page; } }' | 'The default value "five" of @Bindable on page is not valid for the input field SearchInput.page'
        "the type of a component"                  | 'record Search(Object page) {}'                                           | 'The input field SearchInput.page has the type java.lang.Object, which has no GraphQL input type'
    }

    void "an input class without fields fails the build: #description"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            ''' + type + '''

            @GraphQLApi
            class Api {
                @Query
                String search(Search search) { return ""; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains('test.Search has no constructor parameters or writable properties, so the input type SearchInput would have no fields')

        where:
        description            | type
        "no component"         | 'record Search() {}'
        "a read-only property" | 'class Search { public int getPage() { return 1; } }'
    }

    void "a default value of a field that a dependency declares fails the build"() {
        when:
        withDependency('''
                type Query { book(id: ID! = "1"): Book }
                type Book { title: String! }
                ''', []) {
            generate('''
                package test;

                import io.micronaut.core.annotation.Introspected;
                import io.micronaut.graphql.annotation.*;

                @Introspected
                record Book(String title) {}

                @GraphQLApi
                class Api {
                    @Query
                    Book book(@Argument(defaultValue = "\\"2\\"") String id) { return null; }
                }
                ''')
        }

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The field Query.book is declared in the schema of a dependency, which gives the defaults of its arguments")
    }

    void "an enum given to a generic class as its type argument is an enum of the schema: #description"() {
        when:
        String sdl = generate("""
            package test;

            import java.util.List;
            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            enum Genre { @GraphQLName("FICTION") NOVEL, HISTORY }

            @Introspected
            record Box<T>(T value, List<T> all) {}

            class Genres<T> {
                @Query
                T first() { return null; }

                @Query
                int count(T genre) { return 0; }
            }

            @GraphQLApi
            class Api ${api}
            """)

        then:
        sdl.contains("enum Genre {\n  FICTION\n  HISTORY\n}")
        fields.every { sdl.contains(it) }

        where:
        description                                      | api                                                     | fields
        "a property"                                     | "{ @Query Box<Genre> box() { return null; } }"          | ["value: Genre", "all: [Genre]"]
        "an input field"                                 | "{ @Query int count(Box<Genre> box) { return 0; } }"    | ["value: Genre", "all: [Genre]"]
        "the result and an argument of inherited methods" | "extends Genres<Genre> {}"                             | ["first: Genre", "count(genre: Genre): Int!"]
    }

    void "a query that is also a field takes its source as an argument"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Book(String title) {}

            @GraphQLApi
            class Api {
                @Query
                Book book() { return null; }

                @Query("summary")
                @Field("summary")
                String summary(@Source Book book) { return ""; }
            }
            ''')

        then:
        sdl.contains('summary(book: BookInput): String')
        sdl.contains('type Book {\n  title: String\n  summary: String\n}')
        sdl.contains('input BookInput {\n  title: String\n}')
    }

    void "the root field of a query that is also a field names its source argument as any argument is named"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Book(String title) {}

            @GraphQLApi
            class Api {
                @Query
                Book book() { return null; }

                @Query("summary")
                @Field("summary")
                String summary(@Source @Argument("parent") Book book) { return ""; }
            }
            ''')

        then:
        sdl.contains('summary(parent: BookInput): String')
    }

    void "a class is an object type and an input type, named apart, with properties ignored in one of them"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            @GraphQLName(value = "Sketch", input = "SketchDraft")
            class Draft {
                private String title;
                private String note;
                private String owner;
                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
                @GraphQLIgnore(input = false)
                public String getNote() { return note; }
                public void setNote(String note) { this.note = note; }
                @GraphQLIgnore(output = false)
                public String getOwner() { return owner; }
                public void setOwner(String owner) { this.owner = owner; }
            }

            @Introspected
            @GraphQLName("Named")
            record Other(String other) {}

            @GraphQLApi
            class Api {
                @Mutation
                Draft save(Draft draft) { return draft; }

                @Query
                Other other(Other other) { return other; }
            }
            ''')

        then:
        sdl.contains('save(draft: SketchDraft): Sketch')
        sdl.contains('type Sketch {\n  title: String\n  owner: String\n}')
        sdl.contains('input SketchDraft {\n  title: String\n  note: String\n}')
        sdl.contains('other(other: NamedInput): Named')
    }

    void "a wildcard with an upper bound is generated as its bound: #description"() {
        when: "the bounds are written with a wildcard, and without one"
        String sdl = generate(wildcards(members))
        String plain = generate(wildcards(members.replace("? extends ", "")))

        then:
        sdl.contains(expected)
        sdl == plain
        buildSchema(sdl)

        where:
        description                                 | members                                                                                         | expected
        "an enum in an argument"                    | "@Query int count(List<? extends Genre> genres) { return 0; }"                                  | "count(genres: [Genre]): Int!"
        "an open class in an argument"              | "@Query int count(List<? extends Shelf> shelves) { return 0; }"                                 | "count(shelves: [ShelfInput]): Int!"
        "scalars in an argument"                    | "@Query int count(Set<? extends CharSequence> a, List<? extends Integer> b) { return 0; }"      | "count(a: [String], b: [Int]): Int!"
        "an enum in a result"                       | "@Query List<? extends Genre> genres() { return null; }"                                        | "genres: [Genre]\n"
        "an open class in a result"                 | "@Query List<? extends Shelf> shelves() { return null; }"                                       | "shelves: [Shelf]\n"
        "a sealed type in a result"                 | "@Query List<? extends Media> media() { return null; }"                                         | "media: [Media]\n"
        "lists of lists"                            | "@Query List<? extends List<? extends Genre>> grid(List<? extends List<? extends Genre>> of) { return null; }" | "grid(of: [[Genre]]): [[Genre]]\n"
        "lists of arrays"                           | "@Query List<? extends Genre[]> grid(List<? extends Genre[]> of) { return null; }"              | "grid(of: [[Genre]]): [[Genre]]\n"
        "lists of arrays of optional values"        | "@Query List<? extends Optional<Genre>[]> grid(List<? extends Optional<Genre>[]> of) { return null; }" | "grid(of: [[Genre]]): [[Genre]]\n"
        "optional values"                           | "@Query Optional<? extends Genre> first(Optional<? extends Shelf> of) { return null; }"         | "first(of: ShelfInput): Genre\n"
        "an optional list"                          | "@Query Optional<? extends List<? extends Genre>> all(Optional<? extends List<? extends Genre>> of) { return null; }" | "all(of: [Genre]): [Genre]\n"
        "input values"                              | "@Query int count(InputValue<? extends Genre> a, List<? extends InputValue<? extends Genre>> b) { return 0; }" | "count(a: Genre, b: [Genre]): Int!"
        "the elements of a subscription"            | "@Query int count() { return 0; } @Subscription Publisher<? extends Genre> genres() { return null; }" | "type Subscription {\n  genres: Genre\n}"
        "lists of a subscription"                   | "@Query int count() { return 0; } @Subscription Flux<? extends List<? extends Shelf>> shelves() { return null; }" | "type Subscription {\n  shelves: [Shelf]\n}"
        "a subtype of a publisher"                  | "@Query int count() { return 0; } @Subscription Events<String, ? extends Genre> genres() { return null; }" | "type Subscription {\n  genres: Genre\n}"
        "a publisher that is a list"                | "@Query Flux<? extends Genre> genres() { return null; }"                                        | "genres: [Genre]\n"
        "the value of a future"                     | "@Query CompletionStage<? extends Shelf> shelf() { return null; }"                              | "shelf: Shelf\n"
        "a list in the value of a future"           | "@Query CompletableFuture<? extends List<? extends Genre>> genres() { return null; }"           | "genres: [Genre]\n"
        "an optional value of a single publisher"   | "@Query Mono<? extends Optional<? extends Genre>> genre() { return null; }"                     | "genre: Genre\n"
        "a subtype of a future"                     | "@Query Later<String, ? extends Genre> genre() { return null; }"                                | "genre: Genre\n"
        "the data of a result"                      | "@Query DataFetcherResult<? extends Genre> genre() { return null; }"                            | "genre: Genre\n"
        "a list in the data of a result"            | "@Query DataFetcherResult<? extends List<? extends Shelf>> shelves() { return null; }"          | "shelves: [Shelf]\n"
        "lists of the data of a result"             | "@Query List<? extends DataFetcherResult<? extends Genre>> genres() { return null; }"           | "genres: [Genre]\n"
        "the data of a result in a future"          | "@Query CompletionStage<? extends DataFetcherResult<? extends Optional<? extends Genre>>> genre() { return null; }" | "genre: Genre\n"
        "a property"                                | "@Query Library library() { return null; }"                                                     | "type Library {\n  genres: [Genre]\n  shelves: [[Shelf]]\n}"
        "an input field"                            | "@Query int count(Library library) { return 0; }"                                               | "input LibraryInput {\n  genres: [Genre]\n  shelves: [[ShelfInput]]\n}"
        "the type argument of a generic class"      | "@Query Box<? extends Genre> box(Box<? extends Genre> of) { return null; }"                     | "type Box {\n  value: Genre\n}"
        "the type argument that bounds a wildcard"  | "@Query Boxes<Genre> boxes(Boxes<Genre> of) { return null; }"                                   | "type Boxes {\n  values: [Genre]\n}"
        "a type argument that is an array"          | "@Query Box<? extends Genre[]> box(Box<? extends Genre[]> of) { return null; }"                 | "type Box {\n  value: [Genre]\n}"
        "a wildcard that bounds a wildcard"         | "@Query Boxes<? extends Genre> boxes(Boxes<? extends Genre> of) { return null; }"               | "input BoxesInput {\n  values: [Genre]\n}"
        "a generic class used with and without one" | "@Query Box<? extends Genre> first() { return null; } @Query Box<Genre> second() { return null; }" | "first: Box\n  second: Box\n"
        "the node of a connection"                  | "@Query Connection<? extends Shelf> shelves() { return null; }"                                 | "shelves: ShelfConnection\n"
        "the objects and values of a batched field" | "@Query Shelf shelf() { return null; } @Field @Batched Map<? extends Shelf, ? extends List<? extends Genre>> genres(@Source List<? extends Shelf> shelves) { return null; }" | "  genres: [Genre]\n"
        "the values of a batched list"              | "@Query int count() { return 0; } @Field @Batched List<? extends Genre> genre(@Source List<? extends Shelf> shelves) { return null; }" | "  genre: Genre\n"
        "a bound that is nullable"                  | "@NullMarked @Query List<? extends @Nullable Genre> genres(List<? extends @Nullable Genre> of) { return null; }" | "genres(of: [Genre]!): [Genre]!\n"
        "a bound that is not nullable"              | "@NullMarked @Query List<? extends Genre> genres(List<? extends Genre> of) { return null; }"    | "genres(of: [Genre!]!): [Genre!]!\n"
        "a bound that is marked non-null"           | "@Query List<? extends @NonNull Genre> genres(List<? extends @NonNull Genre> of) { return null; }" | "genres(of: [Genre!]): [Genre!]\n"
        "a bound that is an ID"                     | "@Query List<? extends @GraphQLId String> ids(List<? extends @GraphQLId String> of) { return null; }" | "ids(of: [ID]): [ID]\n"
        "a scalar that the use of a list names"     | "@Query @GraphQLScalar(\"Any\") List<? extends Genre> all() { return null; }"                    | "all: [Any]\n"
        "a bound that is a custom scalar"           | "@Query List<? extends Point> points(List<? extends Point> of) { return null; }"                | "points(of: [Point]): [Point]\n"
    }

    void "the values of a batched map are those of the Map that its class is: #result"() {
        when:
        String sdl = generate("""
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.HashMap;
            import java.util.List;
            import java.util.Map;

            @Introspected
            record Book(String title) {}

            class Titles extends HashMap<Book, String> {}

            class ByValue<V, K> extends HashMap<K, V> {}

            class Lists<E> extends ByValue<List<E>, Book> {}

            @GraphQLApi
            class Api {
                @Query Book book() { return null; }

                @Field @Batched $result other(@Source List<Book> books) { return null; }
            }
            """)

        then:
        sdl.contains("other: $type\n")

        where:
        result                                              | type
        "Titles"                                            | "String"
        "ByValue<Integer, Book>"                            | "Int"
        "Lists<String>"                                     | "[String]"
        "java.util.concurrent.CompletionStage<Titles>"      | "String"
    }

    void "a wildcard that no upper bound tells the type of fails the build: #members"() {
        when:
        generate(wildcards(members))

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        members                                                                      | message
        "@Query List<?> all() { return null; }"                                      | "The field Query.all element has the type ?, which stands for any value. Declare a concrete type"
        "@Query List<? extends Object> all() { return null; }"                       | "The field Query.all element has the type ? extends java.lang.Object, which stands for any value. Declare a concrete type"
        "@Query List<? super Genre> all() { return null; }"                          | "The field Query.all element has the type ? super test.Genre, which stands for any value. Declare test.Genre or ? extends test.Genre"
        "@Query List<? super List<Genre>> all() { return null; }"                    | "The field Query.all element has the type ? super java.util.List<test.Genre>, which stands for any value. Declare java.util.List<test.Genre> or ? extends java.util.List<test.Genre>"
        "@Query DataFetcherResult<? super Genre> genre() { return null; }"           | "The field Query.genre has the type ? super test.Genre, which stands for any value. Declare test.Genre or ? extends test.Genre"
        "@Query List<? super Point> all() { return null; }"                          | "The field Query.all element has the type ? super test.Point, which stands for any value. Declare test.Point or ? extends test.Point"
        "@Query Optional<?> first() { return null; }"                                | "The field Query.first has the type ?, which stands for any value. Declare a concrete type"
        "@Query CompletionStage<? super Genre> later() { return null; }"             | "The field Query.later has the type ? super test.Genre, which stands for any value. Declare test.Genre or ? extends test.Genre"
        "@Query Connection<?> page() { return null; }"                               | "The field Query.page node has the type ?, which stands for any value. Declare a concrete type"
        "@Query Box<?> box() { return null; }"                                       | "The field Box.value has no GraphQL type: java.lang.Object stands for any value. Declare a concrete type"
        "@Query Box<? super Genre> a() { return null; } @Query Box<Genre> b() { return null; }" | "The field Box.value has the type ? super test.Genre, which stands for any value. Declare test.Genre or ? extends test.Genre"
        "@Query Box<Genre> a() { return null; } @Query Box<? super Genre> b() { return null; }" | "The field Query.b maps the class test.Box<? super test.Genre> to the GraphQL type Box, which the class test.Box<test.Genre> already maps to"
        "@Query <T> List<? super T> all() { return null; }"                          | "The field Query.all element has the type ? super T, which stands for any value. Declare a concrete type"
        "@Query int count(List<?> all) { return 0; }"                                | "The argument all of Query.count element has the type ?, which stands for any value. Declare a concrete type"
        "@Query int count(List<? super Genre> all) { return 0; }"                    | "The argument all of Query.count element has the type ? super test.Genre, which stands for any value. Declare test.Genre or ? extends test.Genre"
        "@Query int count(List<? super List<Genre>> all) { return 0; }"              | "The argument all of Query.count element has the type ? super java.util.List<test.Genre>, which stands for any value. Declare java.util.List<test.Genre> or ? extends java.util.List<test.Genre>"
        "@Query int count(List<? super Point> all) { return 0; }"                    | "The argument all of Query.count element has the type ? super test.Point, which stands for any value. Declare test.Point or ? extends test.Point"
        "@Query int count(Optional<? super Genre> all) { return 0; }"                | "The argument all of Query.count has the type ? super test.Genre, which stands for any value. Declare test.Genre or ? extends test.Genre"
        "@Query int count(Box<?> box) { return 0; }"                                 | "The input field BoxInput.value has the type java.lang.Object, which has no GraphQL input type"
    }

    void "a dependency's fields are bound, its types extended and its explicit schema extended"() {
        when:
        String sdl = withDependency('''
                schema { query: Root }
                type Root { book(id: ID!): Book }
                type Book { title: String! }
                ''', []) {
            generate('''
                package test;

                import io.micronaut.core.annotation.Introspected;
                import io.micronaut.graphql.annotation.*;

                @Introspected
                record Book(String title) {}

                @GraphQLApi
                class Api {
                    @Query
                    String version() { return "1"; }

                    @Query("book")
                    Book bookById(String id) { return null; }

                    @Field
                    String summary(@Source Book book) { return ""; }

                    @Mutation
                    String touch() { return ""; }
                }
                ''')
        }

        then: "the field the dependency declares is not declared again"
        !sdl.contains('book(')
        sdl.contains('extend type Root {\n  version: String\n}')

        and: "a local field method extends the dependency's type that a local query returns"
        sdl.contains('extend type Book {\n  summary: String\n}')

        and: "the new mutation root is added to the dependency's schema definition"
        sdl.contains('type Mutation {\n  touch: String\n}')
        sdl.contains('extend schema {\n  mutation: Mutation\n}')

        and: "the schemas together are valid"
        TypeDefinitionRegistry registry = new SchemaParser().parse('''
                schema { query: Root }
                type Root { book(id: ID!): Book }
                type Book { title: String! }
                ''')
        registry.merge(new SchemaParser().parse(sdl))
        def schema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING)
        schema.mutationType.name == 'Mutation'
        schema.queryType.getFieldDefinition('version') != null
    }

    void "a sealed hierarchy with an intermediate sealed interface is a union of its concrete types"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;

            sealed interface Result permits Hit, Group {}

            sealed interface Group extends Result permits Team, Club {}

            @Introspected
            record Hit(String text) implements Result {}

            @Introspected
            record Team(String name) implements Group {}

            @Introspected
            record Club(String name, int members) implements Group {}

            @GraphQLApi
            class Api {
                @Query
                List<Result> search() { return List.of(); }
            }
            ''')

        then:
        sdl.contains('union Result = Hit | Team | Club')
    }

    void "the synthetic nullability kapt gives the Java signature of a suspend function is not its result's: #description"() {
        when: "the stubs kapt writes for suspend functions, which return a nullable Object"
        String sdl = generate("""
            package test;

            import io.micronaut.graphql.annotation.*;
            import kotlin.coroutines.Continuation;

            ${nullMarked ? '@org.jspecify.annotations.NullMarked' : ''}
            @GraphQLApi
            final class Greetings {
                // suspend fun greeting(name: String): String
                @Query
                @org.jetbrains.annotations.Nullable
                public Object greeting(@org.jetbrains.annotations.NotNull String name,
                                       @org.jetbrains.annotations.NotNull Continuation<? super String> \$completion) { return null; }

                // suspend fun maybe(): String?, whose nullability kapt does not keep
                @Query
                @org.jetbrains.annotations.Nullable
                public Object maybe(@org.jetbrains.annotations.NotNull Continuation<? super String> \$completion) { return null; }

                // @NullUnmarked suspend fun marked(): String?
                @Query
                @org.jspecify.annotations.NullUnmarked
                @org.jetbrains.annotations.Nullable
                public Object marked(@org.jetbrains.annotations.NotNull Continuation<? super String> \$completion) { return null; }
            }
            """)

        then:
        sdl.contains("  greeting(name: String!): ${result}\n")
        sdl.contains("  maybe: ${result}\n")
        sdl.contains('  marked: String\n')

        where:
        description                                     | nullMarked | result
        "under @NullMarked, a result is non-null"       | true       | 'String!'
        "without @NullMarked, a result is nullable"     | false      | 'String'
    }

    void "a non-null stage of a nullable value gives a nullable field"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.concurrent.CompletionStage;

            @Introspected
            record Book(String title) {}

            @GraphQLApi
            class Api {
                @Query
                @io.micronaut.core.annotation.NonNull
                CompletionStage<@org.jspecify.annotations.Nullable Book> later() { return null; }
            }
            ''')

        then:
        sdl.contains('  later: Book\n')
    }

    void "a nested class is named by its simple name, as the runtime names it"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            class Hero {
                public enum ShirtSize { S, M, L }

                @Introspected
                public static class Cape {
                    private String color;
                    public String getColor() { return color; }
                    public void setColor(String color) { this.color = color; }
                }

                private ShirtSize size;
                private Cape cape;
                public ShirtSize getSize() { return size; }
                public void setSize(ShirtSize size) { this.size = size; }
                public Cape getCape() { return cape; }
                public void setCape(Cape cape) { this.cape = cape; }
            }

            @GraphQLApi
            class Api {
                @Query
                Hero hero() { return null; }

                @Mutation
                Hero save(Hero hero) { return hero; }
            }
            ''')

        then:
        !sdl.contains('$')
        sdl.contains('enum ShirtSize {')
        sdl.contains('type Cape {')
        sdl.contains('input CapeInput {')
        sdl.contains('  size: ShirtSize\n')
        sdl.contains('  cape: Cape\n')
    }

    void "a record component ignored with @GraphQLIgnore is not an input field"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Filter(String text, @GraphQLIgnore String internal) {}

            @GraphQLApi
            class Api {
                @Query
                String find(Filter filter) { return ""; }
            }
            ''')

        then:
        sdl.contains('input FilterInput {\n  text: String\n}')
    }

    void "NullMarked covers the classes nested in the one that has it, up to one with NullUnmarked"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import org.jspecify.annotations.NullMarked;
            import org.jspecify.annotations.NullUnmarked;

            @NullMarked
            @GraphQLApi
            class Api {
                @Query
                Book book(BookInput input) { return null; }

                @Introspected
                record Book(String title, Author author) {}

                @Introspected
                static class Author {
                    public String getName() { return ""; }
                }

                @Introspected
                record BookInput(String title) {}

                @Query
                Legacy.Shelf shelf() { return null; }

                @NullUnmarked
                static class Legacy {
                    @Introspected
                    record Shelf(String label) {}
                }
            }
            ''')

        then:
        sdl.contains("  book(input: BookInput!): Book!\n")
        sdl.contains("type Book {\n  title: String!\n  author: Author!\n}")
        sdl.contains("type Author {\n  name: String!\n}")
        sdl.contains("input BookInput {\n  title: String!\n}")
        sdl.contains("type Shelf {\n  label: String\n}")
    }

    void "an inherited member is under the NullMarked of the class that declares it, not of the class that inherits it"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import org.jspecify.annotations.NullMarked;

            class Plain {
                @Query
                public String maybe(String text) { return null; }
            }

            @NullMarked
            class Marked extends Plain {
                @Query
                public String always(String text) { return ""; }
            }

            @GraphQLApi
            public class Api extends Marked {
            }
            ''')

        then:
        sdl.contains("  always(text: String!): String!\n")
        sdl.contains("  maybe(text: String): String\n")
    }

    void "a Connection of an enum has the enum as its node"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;

            enum Color { RED, GREEN }

            @GraphQLApi
            class Api {
                @Query
                Connection<Color> colors() { return Connection.empty(); }
            }
            ''')

        then:
        sdl.contains("type ColorEdge {\n  node: Color!\n")
        sdl.contains("enum Color {\n  RED\n  GREEN\n}")
    }

    void "an enum of a library whose constants implement an abstract method is an input and an output"() {
        given: "the class file of such an enum is abstract and sealed, which javac does not report for one of the same compilation"
        compileLibrary("Genre", '''
            package lib;

            public enum Genre {
                FICTION { @Override public String shelf() { return "A"; } },
                HISTORY { @Override public String shelf() { return "B"; } };

                public abstract String shelf();
            }
            ''')

        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;
            import lib.Genre;

            @Introspected
            record BookInput(String title, Genre genre, List<Genre> others) {}

            @GraphQLApi
            class Api {
                @Query
                Genre favorite(Genre genre, List<Genre> genres) { return genre; }

                @Mutation
                Genre add(BookInput book) { return book.genre(); }
            }
            ''')

        then:
        sdl.contains("  favorite(genre: Genre, genres: [Genre]): Genre\n")
        sdl.contains("input BookInput {\n  title: String\n  genre: Genre\n  others: [Genre]\n}")
        sdl.contains("enum Genre {\n  FICTION\n  HISTORY\n}")
    }

    void "an enum of a library whose constants have bodies is one member of the sealed type that permits it"() {
        given:
        compileLibrary("Media", '''
            package lib;

            public sealed interface Media permits Media.Channel, Media.Film {

                String getTitle();

                @io.micronaut.core.annotation.Introspected
                enum Channel implements Media {
                    NEWS { @Override public String getTitle() { return "News"; } },
                    SPORT { @Override public String getTitle() { return "Sport"; } };

                    @Override public abstract String getTitle();
                }

                @io.micronaut.core.annotation.Introspected
                final class Film implements Media {
                    @Override public String getTitle() { return "Film"; }
                }
            }
            ''')

        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                lib.Media media() { return null; }
            }
            ''')

        then:
        sdl.contains("interface Media {\n  title: String\n}")
        sdl.contains("type Channel implements Media {\n  title: String\n}")
        sdl.contains("type Film implements Media {\n  title: String\n}")
    }

    void "the parameters of a class compiled without their names cannot name the arguments and input fields of the schema"() {
        given:
        Path library = Files.createTempDirectory(libraryDir, "unnamed-library")
        Path source = library.resolve("Filter.java")
        Files.writeString(source, "package lib; @io.micronaut.core.annotation.Introspected public class Filter { private final String title;"
                + " public Filter(String title) { this.title = title; } public String getTitle() { return title; } }")
        assert ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path"), source.toString()) == 0
        Files.delete(source)
        classpath << library

        when:
        generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                String search(lib.Filter filter) { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Parameter 1 of the constructor of lib.Filter has no name, as its class was compiled without the names of"
                + " its parameters. Compile the class with the -parameters option of javac, or name the parameter with @GraphQLName")
    }

    void "an ignored record component that cannot be null fails the build"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Filter(String text, @GraphQLIgnore int limit) {}

            @GraphQLApi
            class Api {
                @Query
                String find(Filter filter) { return ""; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The constructor parameter limit of test.Filter is ignored with @GraphQLIgnore, but the input type cannot be built without it")
    }

    void "two constructor parameters with the same GraphQL name fail the build"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Filter(String title, @GraphQLName("title") String name) {}

            @GraphQLApi
            class Api {
                @Query
                String find(Filter filter) { return ""; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The input field FilterInput.title is named by both the constructor parameters title and name of test.Filter."
                + " Give one of them another name with @GraphQLName")
    }

    void "a writable property with the GraphQL name of another member fails the build: #member"() {
        when:
        generate("""
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            class Filter {
                ${member == "a constructor parameter" ? "private final String title; public Filter(String title) { this.title = title; } public String getTitle() { return title; }" : "private String title; public String getTitle() { return title; } public void setTitle(String title) { this.title = title; }"}
                private String name;
                @GraphQLName("title")
                public String getName() { return name; }
                public void setName(String name) { this.name = name; }
            }

            @GraphQLApi
            class Api {
                @Query
                String find(Filter filter) { return ""; }
            }
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The input field FilterInput.title is named by both the " + named + " and the property name of test.Filter."
                + " Give one of them another name with @GraphQLName")

        where:
        member                   | named
        "a constructor parameter" | "constructor parameter title"
        "a property"             | "property title"
    }

    void "a module that only resolves fields a dependency declares generates no schema"() {
        when:
        String sdl = withDependency('''
                type Query { book(id: ID!): Book }
                type Book { title: String! }
                ''', []) {
            generate('''
                package test;

                import io.micronaut.core.annotation.Introspected;
                import io.micronaut.graphql.annotation.*;

                @Introspected
                record Book(String title) {}

                @GraphQLApi
                class Api {
                    @Query
                    Book book(String id) { return null; }
                }
                ''')
        }

        then: "the binding is validated against the dependency, and no empty schema is written"
        sdl == null
    }

    void "an ordinary object of a dependency named Mutation becomes the mutation root"() {
        when:
        String sdl = withDependency('''
                schema { query: Root }
                type Root { version: String }
                type Mutation { existing: String }
                ''', ['@query.version', '@mutation.existing']) {
            generate('''
                package test;

                import io.micronaut.graphql.annotation.*;

                @GraphQLApi
                class Api {
                    @Mutation
                    String touch() { return ""; }
                }
                ''')
        }

        then:
        sdl.contains('extend type Mutation {\n  touch: String\n}')
        sdl.contains('extend schema {\n  mutation: Mutation\n}')

        when: "only a field the object declares is resolved"
        String extended = withDependency('''
                schema { query: Root }
                type Root { version: String }
                type Mutation { existing: String }
                ''', ['@query.version']) {
            generate('''
                package test;

                import io.micronaut.graphql.annotation.*;

                @GraphQLApi
                class Api {
                    @Mutation
                    String existing() { return ""; }
                }
                ''')
        }

        then:
        !extended.contains('extend type Mutation')
        extended.contains('extend schema {\n  mutation: Mutation\n}')
    }

    void "a module that only resolves fields of a dependency's generated schema compiles"() {
        when: "the dependency generated its schema at the default path"
        String sdl = withDependency('''
                type Query { book(id: ID!): Book }
                type Book { title: String! }
                ''', [], GENERATED) {
            generate('''
                package test;

                import io.micronaut.core.annotation.Introspected;
                import io.micronaut.graphql.annotation.*;

                @Introspected
                record Book(String title) {}

                @GraphQLApi
                class Api {
                    @Query
                    Book book(String id) { return null; }
                }
                ''')
        }

        then: "it compiles, and writes no schema that would hide the dependency's"
        sdl == null
    }

    void "two uses of a generic class with different type arguments fail the build"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Box<T>(T value) {}

            @Introspected
            record Book(String title) {}

            @Introspected
            record Author(String name) {}

            @GraphQLApi
            class Api {
                @Query
                Box<Book> book() { return null; }

                @Query
                Box<Author> writer() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("maps the class test.Box<test.Author> to the GraphQL type Box, which the class test.Box<test.Book> already maps to")
        e.message.contains("or use a subclass of the generic class for each type argument")
    }

    void "two uses of a generic class with deeply nested, different type arguments fail the build"() {
        when:
        generate('''
            package test;

            import java.util.List;
            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Box<T>(T value) {}

            @Introspected
            record Book(String title) {}

            @Introspected
            record Author(String name) {}

            @GraphQLApi
            class Api {
                @Query
                Box<List<List<List<List<Book>>>>> book() { return null; }

                @Query
                Box<List<List<List<List<Author>>>>> writer() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("maps the class test.Box<java.util.List<java.util.List<java.util.List<java.util.List<test.Author>>>>>"
                + " to the GraphQL type Box, which the class test.Box<java.util.List<java.util.List<java.util.List<java.util.List<test.Book>>>>> already maps to")
    }

    void "two uses of a generic class with an array and a plain type argument fail the build"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Box<T>(T value) {}

            @Introspected
            record Book(String title) {}

            @GraphQLApi
            class Api {
                @Query
                Box<Book> book() { return null; }

                @Query
                Box<Book[]> books() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("maps the class test.Box<test.Book[]> to the GraphQL type Box, which the class test.Box<test.Book> already maps to")
    }

    void "a generic class with a recursive bound maps to one GraphQL type"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            record Ranked<T extends Comparable<T>>(T value) {}

            @GraphQLApi
            class Api {
                @Query
                Ranked<String> first() { return null; }

                @Query
                Ranked<String> second() { return null; }
            }
            ''')

        then:
        sdl.contains('type Ranked {')
    }

    void "the elements of a list can be wrapped, and are then nullable, at each level"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.InputValue;
            import org.jspecify.annotations.NullMarked;
            import java.util.List;
            import java.util.Optional;
            import java.util.OptionalInt;

            @NullMarked
            @Introspected
            record Filter(List<InputValue<String>> words) {}

            @NullMarked
            @GraphQLApi
            class Api {
                @Query
                String values(List<InputValue<Integer>> values) { return ""; }

                @Query
                String nested(List<List<InputValue<Integer>>> values) { return ""; }

                @Query
                String wrapped(InputValue<List<Optional<Integer>>> values) { return ""; }

                @Query
                String primitives(List<OptionalInt> values) { return ""; }

                @Query
                String ids(List<InputValue<@GraphQLId String>> values) { return ""; }

                @Query
                String objects(List<InputValue<Filter>> values) { return ""; }
            }
            ''')

        then:
        sdl.contains('values(values: [Int]!): String!')
        sdl.contains('nested(values: [[Int]!]!): String!')
        sdl.contains('wrapped(values: [Int]): String!')
        sdl.contains('primitives(values: [Int]!): String!')
        sdl.contains('ids(values: [ID]!): String!')
        sdl.contains('objects(values: [FilterInput]!): String!')
        sdl.contains('input FilterInput {\n  words: [String]!\n}')
    }

    void "an array of optional values keeps its list dimension, as an input and as an output"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.InputValue;
            import java.util.List;
            import java.util.Optional;
            import java.util.OptionalDouble;
            import java.util.OptionalInt;
            import java.util.OptionalLong;

            @Introspected
            record Filter(List<OptionalInt[]> rows) {}

            @GraphQLApi
            class Api {
                @Query
                String nested(List<OptionalInt[]> values) { return ""; }

                @Query
                String array(OptionalLong[] values) { return ""; }

                @Query
                String deep(OptionalDouble[][] values) { return ""; }

                @Query
                String wrapped(InputValue<OptionalInt[]> values) { return ""; }

                @Query
                String optionals(Optional<String>[] values) { return ""; }

                @Query
                String filter(Filter filter) { return ""; }

                @Query
                OptionalInt[] counts() { return new OptionalInt[0]; }
            }
            ''')

        then:
        sdl.contains('nested(values: [[Int]]): String')
        sdl.contains('array(values: [Long]): String')
        sdl.contains('deep(values: [[Float]]): String')
        sdl.contains('wrapped(values: [Int]): String')
        sdl.contains('optionals(values: [String]): String')
        sdl.contains('input FilterInput {\n  rows: [[Int]]\n}')
        sdl.contains('counts: [Int]')
    }

    void "the elements of an output list can be optional, and are then nullable, at each level"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import org.jspecify.annotations.NullMarked;
            import java.util.List;
            import java.util.Optional;
            import java.util.OptionalInt;

            @NullMarked
            @Introspected
            record Book(String title, List<Optional<String>> notes) {}

            @NullMarked
            @GraphQLApi
            class Api {
                @Query
                @SuppressWarnings("unchecked")
                Optional<String>[] names() { return new Optional[0]; }

                @Query
                List<Optional<Book>> books() { return List.of(); }

                @Query
                List<OptionalInt> counts() { return List.of(); }

                @Query
                List<List<Optional<String>>> nested() { return List.of(); }

                @Query
                List<Optional<@GraphQLId String>> ids() { return List.of(); }

                @Query
                Optional<List<Optional<String>>> wrapped() { return Optional.empty(); }

                @Query
                List<graphql.execution.DataFetcherResult<Optional<String>>> results() { return List.of(); }
            }
            ''')

        then:
        sdl.contains('names: [String]!')
        sdl.contains('books: [Book]!')
        sdl.contains('counts: [Int]!')
        sdl.contains('nested: [[String]!]!')
        sdl.contains('ids: [ID]!')
        sdl.contains('wrapped: [String]\n')
        sdl.contains('results: [String]!')
        sdl.contains('notes: [String]!')
    }

    void "an ignored InputValue component need not be nullable"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.InputValue;

            @Introspected
            record Filter(String text, @GraphQLIgnore @NonNull InputValue<String> source) {}

            @GraphQLApi
            class Api {
                @Query
                String find(Filter filter) { return ""; }
            }
            ''')

        then:
        sdl.contains('input FilterInput {\n  text: String\n}')
    }

    void "NullMarked makes return types, arguments, fields, and list elements non-null unless @Nullable"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import org.jspecify.annotations.NullMarked;
            import org.jspecify.annotations.Nullable;
            import java.util.List;

            @NullMarked
            @Introspected
            record Book(String title, @Nullable String subtitle, List<String> tags, List<@Nullable String> notes) {}

            @NullMarked
            @GraphQLApi
            class Api {
                @Query
                List<Book> books(List<String> ids, @Nullable String filter) { return List.of(); }
            }
            ''')

        then:
        sdl.contains('books(ids: [String!]!, filter: String): [Book!]!')
        sdl.contains('title: String!')
        sdl.contains('subtitle: String')
        sdl.contains('tags: [String!]!')
        sdl.contains('notes: [String]!')
    }

    void "supports TYPE_USE GraphQLId, rejects @GraphQLId on Map or Object, and maps OptionalInt/Long/Double"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import java.util.List;
            import java.util.OptionalDouble;
            import java.util.OptionalInt;
            import java.util.OptionalLong;

            @GraphQLApi
            class Api {
                @Query
                List<@GraphQLId String> ids() { return List.of(); }

                @Query
                OptionalInt count() { return OptionalInt.empty(); }

                @Query
                OptionalLong bigCount() { return OptionalLong.empty(); }

                @Query
                OptionalDouble ratio(OptionalInt limit) { return OptionalDouble.empty(); }
            }
            ''')

        then:
        sdl.contains('ids: [ID]')
        sdl.contains('count: Int')
        sdl.contains('bigCount: Long')
        sdl.contains('ratio(limit: Int): Float')

        when:
        generate('''
            package test;
            import io.micronaut.graphql.annotation.*;
            import java.util.Map;
            @GraphQLApi
            class BadIdApi {
                @Query @GraphQLId Map<String, Object> bad() { return Map.of(); }
            }
            ''')

        then:
        thrown(RuntimeException)
    }

    void "supports sealed diamonds, rejects non-sealed intermediate subtypes, and adds @Field on generated Connection"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;

            sealed interface Media permits SubMedia, OtherMedia {}
            sealed interface SubMedia extends Media permits Book {}
            sealed interface OtherMedia extends Media permits Book {}
            @Introspected record Book(String title) implements SubMedia, OtherMedia {}

            @GraphQLApi
            class Api {
                @Query
                Media item() { return null; }

                @Query
                Connection<Book> books() { return null; }

                @Field(type = "BookConnection")
                int totalCount(@Source Connection<Book> connection) { return 0; }
            }
            ''')

        then:
        sdl.contains('union Media = Book\n')
        sdl.contains('type BookConnection {\n  edges: [BookEdge!]!\n  pageInfo: PageInfo!\n  totalCount: Int!\n}')

        when:
        generate('''
            package test;
            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            sealed interface Media permits NonSealedSub {}
            non-sealed interface NonSealedSub extends Media {}
            @GraphQLApi
            class BadSealedApi {
                @Query Media item() { return null; }
            }
            ''')

        then:
        thrown(RuntimeException)
    }

    void "adds @Field resolvers to the generated Edge of a Connection"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;
            import io.micronaut.graphql.pagination.Edge;

            @Introspected record Book(String title) {}

            @GraphQLApi
            class Api {
                @Query
                Connection<Book> books() { return null; }

                @Field(type = "BookEdge", value = "rank")
                int rank(@Source Edge<Book> edge) { return 0; }

                @Field(type = "BookEdge")
                String cursor(@Source Edge<Book> edge) { return null; }
            }
            ''')

        then: "the resolver adds its field, and one for a generated field replaces it"
        sdl.contains('type BookEdge {\n  node: Book!\n  cursor: String!\n  rank: Int!\n}')
    }

    void "a resolver of a generated Connection field keeps its type, and adds its description and directives"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;
            import io.micronaut.graphql.pagination.Edge;
            import io.micronaut.graphql.pagination.PageInfo;

            @Introspected record Book(String title) {}

            @GraphQLApi
            class Api {
                @Query
                Connection<Book> books() { return null; }

                @Field(type = "BookEdge")
                @GraphQLDescription("The old cursor")
                @GraphQLDeprecated("Use the new cursor")
                String cursor(@Source Edge<Book> edge) { return null; }

                @Field(type = "BookConnection")
                @GraphQLDeprecated("Use pages")
                PageInfo pageInfo(@Source Connection<Book> connection) { return null; }
            }
            ''')

        then:
        sdl.contains('type BookEdge {\n  node: Book!\n  "The old cursor"\n  cursor: String! @deprecated(reason: "Use the new cursor")\n}')
        sdl.contains('  pageInfo: PageInfo! @deprecated(reason: "Use pages")\n')
        sdl.count('cursor: String!') == 1
    }

    void "a resolver that returns the page information shares the PageInfo type of the connections"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;
            import io.micronaut.graphql.pagination.PageInfo;

            @Introspected record Book(String title) {}

            @GraphQLApi
            class Api {
                @Query
                Connection<Book> books() { return null; }

                @Query
                PageInfo pageInfo() { return null; }
            }
            ''')

        then:
        sdl.count('type PageInfo') == 1
        def query = new SchemaParser().parse(sdl).getType('Query').get() as graphql.language.ObjectTypeDefinition
        graphql.language.AstPrinter.printAst(query.fieldDefinitions.find { it.name == 'pageInfo' }.type) == 'PageInfo'
        sdl =~ /type PageInfo \{[^}]*hasNextPage: Boolean![^}]*}/
    }

    void "a resolver adds a field to the generated PageInfo type"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;
            import io.micronaut.graphql.pagination.PageInfo;

            @Introspected record Book(String title) {}

            @GraphQLApi
            class Api {
                @Query
                Connection<Book> books() { return null; }

                @Field
                String label(@Source PageInfo info) { return null; }
            }
            ''')

        then:
        sdl =~ /type PageInfo \{[^}]*hasNextPage: Boolean![^}]*endCursor: String[^}]*label: String[^}]*}/
        sdl.count('type PageInfo') == 1
    }

    void "deduplicates renamed constructor parameter and property in inputObject"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            class ItemInput {
                private String name;
                ItemInput(@GraphQLName("displayName") String name) { this.name = name; }
                public String getName() { return name; }
                public void setName(String name) { this.name = name; }
            }

            @GraphQLApi
            class Api {
                @Query
                String save(ItemInput input) { return ""; }
            }
            ''')

        then:
        sdl.contains('input ItemInput {\n  displayName: String\n}')
        !sdl.contains('\n  name:')
    }

    void "a constructor parameter has the input name of its property, when only the setter names it"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Introspected
            class Badge {
                private String code;
                Badge(String code) { this.code = code; }
                public String getCode() { return code; }
                @GraphQLName(input = "codeIn")
                public void setCode(String code) { this.code = code; }
            }

            @GraphQLApi
            class Api {
                @Query
                Badge save(Badge badge) { return badge; }
            }
            ''')

        then: "one input field, named as the setter names it, and the output field keeps its name"
        sdl.contains('input BadgeInput {\n  codeIn: String\n}')
        sdl.contains('type Badge {\n  code: String\n}')
    }

    void "a property has the nullability of its accessor, and of its field where the accessor says nothing, for its list and its elements"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;
            import org.jspecify.annotations.NonNull;
            import org.jspecify.annotations.Nullable;

            @Introspected
            class Shelf {
                private List<@NonNull String> tags;
                private List<@NonNull List<@NonNull String>> rows;
                private @NonNull List<String> labels;

                public @Nullable List<String> getTags() { return tags; }
                public void setTags(@NonNull List<String> tags) { this.tags = tags; }

                public @NonNull List<List<@Nullable String>> getRows() { return rows; }
                public void setRows(List<List<String>> rows) { this.rows = rows; }

                public List<@NonNull String> getLabels() { return labels; }
                public void setLabels(@Nullable List<@NonNull String> labels) { this.labels = labels; }
            }

            @GraphQLApi
            class Api {
                @Query
                Shelf save(Shelf shelf) { return shelf; }
            }
            ''')

        then:
        sdl.contains('type Shelf {\n  tags: [String!]\n  rows: [[String]!]!\n  labels: [String!]!\n}')
        sdl.contains('input ShelfInput {\n  tags: [String!]!\n  rows: [[String!]!]\n  labels: [String!]\n}')
    }

    void "a property has the annotations of its accessor's type, and of its field's where that has none, for each list and array"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;
            import java.util.Optional;
            import org.jspecify.annotations.NonNull;
            import org.jspecify.annotations.Nullable;

            @Introspected
            class Shelf {
                private List<@NonNull String> bookIds;
                private List<@NonNull List<String>>[] rows;
                private @NonNull String[] names;
                private String @NonNull [] labels;
                private List<@GraphQLId @NonNull Long> readerIds;
                private List<@GraphQLScalar("Isbn") @NonNull String> isbns;
                private Optional<List<@NonNull String>> tags;

                public @Nullable List<@GraphQLId String> getBookIds() { return bookIds; }
                public void setBookIds(List<@GraphQLId String> bookIds) { this.bookIds = bookIds; }

                public List<List<@Nullable String>>[] getRows() { return rows; }
                public void setRows(List<List<@NonNull String>> @NonNull [] rows) { this.rows = rows; }

                public String @Nullable [] getNames() { return names; }
                public void setNames(String[] names) { this.names = names; }

                public @Nullable String[] getLabels() { return labels; }
                public void setLabels(@NonNull String[] labels) { this.labels = labels; }

                public @Nullable List<Long> getReaderIds() { return readerIds; }
                public void setReaderIds(List<Long> readerIds) { this.readerIds = readerIds; }

                public @Nullable List<String> getIsbns() { return isbns; }
                public void setIsbns(List<String> isbns) { this.isbns = isbns; }

                public Optional<List<String>> getTags() { return tags; }
                public void setTags(Optional<List<String>> tags) { this.tags = tags; }
            }

            @GraphQLApi
            class Api {
                @Query
                Shelf save(Shelf shelf) { return shelf; }
            }
            ''')

        then:
        sdl.contains("""\
            type Shelf {
              bookIds: [ID!]
              rows: [[[String]!]]
              names: [String!]
              labels: [String]!
              readerIds: [ID!]
              isbns: [Isbn!]
              tags: [String!]
            }""".stripIndent())
        sdl.contains("""\
            input ShelfInput {
              bookIds: [ID!]
              rows: [[[String!]!]]!
              names: [String!]
              labels: [String!]!
              readerIds: [ID!]
              isbns: [Isbn!]
              tags: [String!]
            }""".stripIndent())
    }

    void "the elements that a wildcard bounds are the scalar that the field's type tells"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;
            import org.jspecify.annotations.NonNull;

            final class BookKey {
                private final String value;
                BookKey(String value) { this.value = value; }
                @Override public String toString() { return value; }
            }

            @Introspected
            class Shelf {
                private List<@GraphQLId @NonNull BookKey> books;

                public List<? extends BookKey> getBooks() { return books; }
                public void setBooks(List<? extends BookKey> books) { this.books = (List<BookKey>) books; }
            }

            @GraphQLApi
            class Api {
                @Query
                Shelf save(Shelf shelf) { return shelf; }
            }
            ''')

        then:
        sdl.contains("""\
            type Shelf {
              books: [ID!]
            }""".stripIndent())
        sdl.contains("""\
            input ShelfInput {
              books: [ID!]
            }""".stripIndent())
    }

    void "a wildcard with a lower bound stands for any value, whatever the scalar of the field's type: #annotation"() {
        when:
        generate("""
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;

            @Introspected
            class Shelf {
                private List<$annotation Long> books;

                public List<? super Long> getBooks() { return books; }
                public void setBooks(List<Long> books) { this.books = books; }
            }

            @GraphQLApi
            class Api {
                @Query
                Shelf shelf() { return null; }
            }
            """)

        then:
        RuntimeException e = thrown()
        e.message.contains("The field Shelf.books element has the type ? super java.lang.Long, which stands for any value."
                + " Declare java.lang.Long or ? extends java.lang.Long")

        where:
        annotation << ['@GraphQLScalar("Isbn")', '@GraphQLId']
    }

    void "a property has the type of its accessor, also where the field, which has a nullability, has another"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.ArrayList;
            import java.util.List;
            import org.jspecify.annotations.NonNull;
            import org.jspecify.annotations.Nullable;

            sealed interface Animal permits Dog { String getName(); }

            @Introspected
            record Dog(String name) implements Animal { public String getName() { return name; } }

            @Introspected
            class Owner {
                private List<@NonNull Dog> pets;
                private List<@NonNull Dog> dogs;
                private @NonNull String tags;
                private @NonNull String names;

                public @Nullable List<Animal> getPets() { return new ArrayList<>(pets); }
                public void setPets(List<Dog> pets) { this.pets = pets; }

                public List<Animal> getDogs() { return new ArrayList<>(dogs); }
                public void setDogs(List<Dog> dogs) { this.dogs = dogs; }

                public List<String> getTags() { return List.of(tags.split(",")); }
                public void setTags(List<String> tags) { this.tags = String.join(",", tags); }

                public String[] getNames() { return names.split(","); }
                public void setNames(String[] names) { this.names = String.join(",", names); }
            }

            @GraphQLApi
            class Api {
                @Query
                Owner owner() { return null; }
            }
            ''')

        then:
        sdl.contains('type Owner {\n  pets: [Animal]\n  dogs: [Animal]\n  tags: [String]\n  names: [String]\n}')
    }

    void "an iterable class mapped to a scalar is one value of it, as an output and an input"() {
        given:
        options[GraphQLApiVisitor.SCALARS_OPTION] = "test.Path=Route"

        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import java.util.Iterator;
            import java.util.List;

            @GraphQLScalar("Point")
            record Coordinates(double latitude, double longitude) implements Iterable<Double> {
                public Iterator<Double> iterator() { return List.of(latitude, longitude).iterator(); }
            }

            record Path(List<Coordinates> stops) implements Iterable<Coordinates> {
                public Iterator<Coordinates> iterator() { return stops.iterator(); }
            }

            @Introspected
            record Place(String name, Coordinates location, Path route) {}

            @GraphQLApi
            class Api {
                @Query
                Place near(Coordinates at, Path along) { return null; }

                @Query
                @GraphQLScalar("Url")
                List<String> links() { return null; }
            }
            ''')

        then:
        sdl.contains('  near(at: Point, along: Route): Place\n')
        sdl.contains('  location: Point\n')
        sdl.contains('  route: Route\n')
        sdl.contains('  links: [Url]\n')
        sdl.contains('scalar Point\n')
        sdl.contains('scalar Route\n')
        !sdl.contains('[Point]')

    }

    void "a nested class mapped to a scalar without a name gives it its simple name, as Class.getSimpleName() does"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import java.util.Iterator;
            import java.util.List;
            import test.Types.*;

            class Types {
                @GraphQLScalar
                record Money(String amount) {}

                @GraphQLScalar
                record Route(List<String> stops) implements Iterable<String> {
                    public Iterator<String> iterator() { return stops.iterator(); }
                }

                record Isbn(String text) {}

                record Weight(double grams) {}
            }

            @GraphQLApi
            class Api {
                @Query
                Money price(Money above) { return null; }

                @Query
                Route route(Route along) { return null; }

                @Query
                @GraphQLScalar
                Isbn isbn() { return null; }

                @Query
                List<@GraphQLScalar Weight> weights() { return null; }
            }
            ''')

        then: "of the class, of a collection class, of the method and of the use of a type"
        sdl.contains('  price(above: Money): Money\n')
        sdl.contains('  route(along: Route): Route\n')
        sdl.contains('  isbn: Isbn\n')
        sdl.contains('  weights: [Weight]\n')
        sdl.contains('scalar Isbn\n')
        sdl.contains('scalar Money\n')
        sdl.contains('scalar Route\n')
        sdl.contains('scalar Weight\n')
    }

    void "a resolver for a generated connection field replaces it rather than declaring it again"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;
            import io.micronaut.graphql.pagination.PageInfo;
            import org.jspecify.annotations.NonNull;

            @Introspected record Book(String title) {}

            @GraphQLApi
            class Api {
                @Query
                Connection<Book> books() { return null; }

                @Field(type = "BookConnection", value = "pageInfo")
                @NonNull PageInfo pageInfo(@Source Connection<Book> connection) { return null; }
            }
            ''')

        then:
        sdl.contains('type BookConnection {\n  edges: [BookEdge!]!\n  pageInfo: PageInfo!\n}')
    }

    void "the user of the request is bound from the request, and is not an argument of the field"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import io.micronaut.security.authentication.Authentication;
            import java.security.Principal;
            import java.util.Optional;
            import org.jspecify.annotations.Nullable;

            @GraphQLApi
            class Api {
                @Query
                @Nullable String me(Authentication authentication, Optional<Authentication> optional, @Nullable Principal principal,
                                    @Nullable String greeting) { return null; }
            }
            ''')

        then:
        sdl.contains('me(greeting: String): String')
        !sdl.contains('Authentication')
        !sdl.contains('Principal')
    }

    void "supports @GraphQLScalar, scalar options, @GraphQLDeprecated reasons, and @GraphQLDirective"() {
        given:
        options[GraphQLApiVisitor.SCALARS_OPTION] = "java.time.Duration=Duration"

        when:
        String sdl = withDependency('''
            directive @key(fields: String!) on OBJECT
            directive @tag(name: String!) on FIELD_DEFINITION
            ''', []) {
            generate('''
                package test;

                import io.micronaut.core.annotation.Introspected;
                import io.micronaut.graphql.annotation.*;
                import java.time.Duration;

                @GraphQLScalar
                @Introspected
                record Money(String amount) {}

                class Units {
                    @GraphQLScalar
                    @Introspected
                    record Weight(String grams) {}
                }

                @GraphQLDirective("@key(fields: \\"id\\")")
                @Introspected
                record Product(@GraphQLId String id,
                               Money price,
                               Duration ttl,
                               Units.Weight weight,
                               @GraphQLDeprecated("Use displayName instead") String legacyName) {}

                @GraphQLApi
                class Api {
                    @Query
                    @GraphQLDirective("tag(name: \\"catalog\\")")
                    Product product() { return null; }
                }
                ''')
        }

        then:
        sdl.contains('scalar Duration\n')
        sdl.contains('scalar Money\n')
        sdl.contains('type Product @key(fields: "id") {')
        sdl.contains('  price: Money\n')
        sdl.contains('  ttl: Duration\n')
        sdl.contains('scalar Weight\n')
        sdl.contains('  weight: Weight\n')
        sdl.contains('  legacyName: String @deprecated(reason: "Use displayName instead")\n')
        sdl.contains('  product: Product @tag(name: "catalog")\n')

    }

    void "a file of a multipart request maps to Upload, as an argument, an element of a list and an input field"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.InputValue;
            import io.micronaut.http.multipart.CompletedFileUpload;
            import java.util.List;

            @Introspected
            record Album(@NonNull String title, CompletedFileUpload cover, @NonNull List<@NonNull CompletedFileUpload> photos) {}

            @GraphQLApi
            class Api {
                @Query
                String version() { return ""; }

                @Mutation
                String one(@NonNull CompletedFileUpload file) { return ""; }

                @Mutation
                String optional(InputValue<CompletedFileUpload> file) { return ""; }

                @Mutation
                String many(@NonNull List<@NonNull CompletedFileUpload> files) { return ""; }

                @Mutation
                String album(@NonNull Album album) { return ""; }
            }
            ''')

        then:
        sdl.count("scalar Upload\n") == 1
        sdl.contains("  one(file: Upload!): String\n")
        sdl.contains("  optional(file: Upload): String\n")
        sdl.contains("  many(files: [Upload!]!): String\n")
        sdl.contains("input AlbumInput {\n  title: String!\n  cover: Upload\n  photos: [Upload!]!\n}")
    }

    void "the Upload scalar is not declared by a module that does not use it"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                String version() { return ""; }
            }
            ''')

        then:
        !sdl.contains("Upload")
    }

    void "a field cannot return a file of a multipart request"() {
        when:
        generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import io.micronaut.http.multipart.CompletedFileUpload;

            @GraphQLApi
            class Api {
                @Query
                CompletedFileUpload cover() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The field Query.cover has the type Upload in the schema, a file of a multipart request, which a field cannot return")
    }

    void "the mapping of the application wins over that of a file to Upload, and can name its own scalar Upload"() {
        given:
        options[GraphQLApiVisitor.SCALARS_OPTION] = "io.micronaut.http.multipart.CompletedFileUpload=File"

        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import io.micronaut.http.multipart.CompletedFileUpload;

            @GraphQLScalar("Upload")
            record Asset(String url) {}

            @GraphQLApi
            class Api {
                @Query
                Asset asset(Asset like, CompletedFileUpload file) { return null; }
            }
            ''')

        then:
        sdl.contains("scalar File\n")
        sdl.contains("scalar Upload\n")
        sdl.contains("  asset(like: Upload, file: File): Upload\n")
    }

    void "an iterable class or a map mapped to a built-in scalar is one value of it, as an output and an input"() {
        given:
        options[GraphQLApiVisitor.SCALARS_OPTION] = "test.Codes=ID,test.Keys=ID"

        when:
        String sdl = generate('''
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
        sdl.contains('  all(codes: [ID]): [String]\n')
        sdl.contains('  book(input: BookInput, words: String, codes: ID, labels: String, keys: ID): Book\n')
        sdl.contains('type Book {\n  title: String\n  words: String\n  codes: ID\n  labels: String\n  keys: ID\n  index: ID\n  summary: String\n}')
        sdl.contains('input BookInput {\n  words: String\n  codes: ID\n  labels: String\n  keys: ID\n}')
    }

    void "a module with no dependency declares the directives it applies"() {
        when: "the example of @GraphQLDirective, in a module of its own"
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @GraphQLDirective("@key(fields: \\"id\\")")
            @Introspected
            record Product(@GraphQLId String id, String name) {}

            @GraphQLApi
            @GraphQLDirectiveDefinition("directive @key(fields: String!) repeatable on OBJECT | INTERFACE")
            @GraphQLDirectiveDefinition("directive @audited on FIELD_DEFINITION")
            class Api {
                @Query
                @GraphQLDirective("@audited")
                Product product() { return null; }
            }
            ''')

        then: "the definitions come first, in the order of their names, and the schema is valid"
        sdl.contains('''directive @audited on FIELD_DEFINITION

directive @key(fields: String!) repeatable on OBJECT | INTERFACE
''')
        sdl.indexOf("directive @audited") < sdl.indexOf("type Query")
        sdl.contains('type Product @key(fields: "id") {')
        sdl.contains('  product: Product @audited\n')
        buildSchema(sdl).getObjectType("Product").getAppliedDirective("key") != null
    }

    void "the block strings that describe a directive definition and its arguments keep their text"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            @GraphQLDirectiveDefinition("\\"\\"\\"\\nAudits a field.\\n\\nOn every read.\\n\\"\\"\\"\\ndirective @audited(\\"\\"\\"\\nThe log,\\nby name\\n\\"\\"\\" log: String) on FIELD_DEFINITION")
            class Api {
                @Query
                @GraphQLDirective("@audited(log: \\"reads\\")")
                String hello() { return null; }
            }
            ''')

        then: "both descriptions are block strings on lines of their own, the argument's within the definition's argument list"
        sdl.contains('''"""
Audits a field.

On every read.
"""
directive @audited(
  """
  The log,
  by name
  """
  log: String
) on FIELD_DEFINITION
''')
        def directive = buildSchema(sdl).getDirective("audited")
        directive.description == "Audits a field.\n\nOn every read."
        directive.getArgument("log").description == "The log,\nby name"
    }

    void "a directive that is applied but not declared fails the build"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @GraphQLDirective("@key(fields: \\"id\\")")
            @Introspected
            record Product(@GraphQLId String id) {}

            @GraphQLApi
            class Api {
                @Query
                Product product() { return null; }
            }
            ''')

        then: "the error names where the generated schema applies it"
        def e = thrown(RuntimeException)
        e.message.contains("key")
        e.message.find(~/META-INF\/micronaut\/graphql\/generated\/[^\/]+\/schema\.graphqls:\d+:\d+: The GraphQL schema is invalid: .*key/)
    }

    void "a directive definition is checked"() {
        when:
        withDependency('''
            directive @key(fields: String!) on OBJECT
            ''', []) {
            generate("""
                package test;

                import io.micronaut.graphql.annotation.*;

                @GraphQLApi
                @GraphQLDirectiveDefinition(${literal(definition)})
                class Api {
                    @Query
                    String version() { return ""; }
                }
                """)
        }

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        definition                                       | message
        "type Book { title: String }"                    | "is not a directive definition"
        "directive @a on OBJECT directive @b on OBJECT"  | "is not a directive definition"
        "directive @a on"                                | "is not a directive definition"
        "directive @key(fields: String!) on OBJECT"      | "The directive @key is already defined by a dependency"
    }

    void "root fields are listed in the order of their names, whatever the order the classes are visited in"() {
        when:
        String sdl = generate(source)

        then:
        sdl.contains('''type Query {
  alpha: String
  beta: String
  book: Book
  delta: String
  gamma: String
}''')
        sdl.contains('''type Book {
  title: String
  isbn: String
  pages: Int!
}''')

        where:
        source << [ZULU_API + ALPHA_API, ALPHA_API + ZULU_API].collect { "package test;\nimport io.micronaut.graphql.annotation.*;\n" + BOOK + it }
    }

    static final String BOOK = '''
        @io.micronaut.core.annotation.Introspected
        record Book(String title) {}
        '''

    static final String ZULU_API = '''
        @GraphQLApi
        class ZuluApi {
            @Query String gamma() { return ""; }
            @Query String beta() { return ""; }
            @Field int pages(@Source Book book) { return 1; }
        }
        '''

    static final String ALPHA_API = '''
        @GraphQLApi
        class AlphaApi {
            @Query String delta() { return ""; }
            @Query String alpha() { return ""; }
            @Query Book book() { return null; }
            @Field String isbn(@Source Book book) { return ""; }
        }
        '''

    void "a sealed interface whose implementations are records has the fields of its accessors"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.*;
            import java.util.List;

            @Introspected
            sealed interface Media permits Book, Podcast {
                @NonNull String title();
                int length();
            }

            @Introspected
            record Book(@NonNull String title, int length, String isbn) implements Media {}

            @Introspected
            record Podcast(@NonNull String title, int length, @GraphQLName("host") String presenter) implements Media {}

            @GraphQLApi
            class Api {
                @Query
                List<Media> media() { return List.of(); }
            }
            ''')

        then: "the interface has the accessors' fields, which the records implement with their components"
        sdl.contains('''interface Media {
  title: String!
  length: Int!
}''')
        sdl.contains('''type Book implements Media {
  title: String!
  length: Int!
  isbn: String
}''')
        sdl.contains('''type Podcast implements Media {
  title: String!
  length: Int!
  host: String
}''')
        buildSchema(sdl) != null
    }

    void "a @GraphQLDirective whose text has definitions after its directives fails the build: #text"() {
        when:
        generate("""
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                @GraphQLDirective("${text}")
                String hello() { return ""; }
            }
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Invalid @GraphQLDirective '" + text + "': it may contain only directives")

        where:
        text << ["tag scalar Extra", "@tag type Extra { id: ID }"]
    }

    void "the record accessors of a sealed interface do not have the annotations of the interface"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @GraphQLName("Media")
            @GraphQLDescription("A medium")
            @GraphQLDirective("@tag(name: \\"type\\")")
            @Deprecated
            sealed interface Medium permits Disc {
                String title();

                @GraphQLName("by")
                @GraphQLDescription("The author")
                @GraphQLDirective("@tag(name: \\"field\\")")
                @Deprecated
                String author();
            }

            @Introspected
            record Disc(String title, @GraphQLName("by") String author) implements Medium {}

            @GraphQLDirectiveDefinition("directive @tag(name: String!) on INTERFACE | FIELD_DEFINITION")
            @GraphQLApi
            class Api {
                @Query
                Medium medium() { return null; }
            }
            ''')

        then: "each accessor has its own"
        sdl.contains('''"A medium"
interface Media @tag(name: "type") {
  title: String
  "The author"
  by: String @deprecated @tag(name: "field")
}''')
    }

    void "the annotations of a @GraphQLApi class are not those of the fields of its methods"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;
            import io.micronaut.graphql.pagination.PageInfo;
            import org.jspecify.annotations.NullMarked;
            import org.jspecify.annotations.Nullable;
            import org.reactivestreams.Publisher;

            @Introspected
            record Book(String title) {}

            @GraphQLDirectiveDefinition("directive @tag(name: String!) on FIELD_DEFINITION")
            @GraphQLDescription("The API")
            @GraphQLName("Library")
            @GraphQLDirective("@tag(name: \\"class\\")")
            @Deprecated
            @NullMarked
            @GraphQLApi
            class Api {
                @Query
                String plain(String text) { return text; }

                @Query
                @GraphQLDescription("Its own")
                @GraphQLDirective("@tag(name: \\"method\\")")
                @Deprecated
                @Nullable String annotated() { return null; }

                @Query
                Connection<Book> books() { return null; }

                @Mutation
                String change() { return ""; }

                @Subscription
                Publisher<String> changes() { return null; }

                @Field
                String author(@Source Book book) { return ""; }

                @Field(type = "BookConnection")
                PageInfo pageInfo(@Source Connection<Book> books) { return null; }

                @Field(type = "BookConnection")
                int total(@Source Connection<Book> books) { return 0; }
            }
            ''')

        then: "each field has only what its method declares, and the class still marks their types non-null"
        sdl.contains('''type Query {
  "Its own"
  annotated: String @deprecated @tag(name: "method")
  books: BookConnection!
  plain(text: String!): String!
}''')
        sdl.contains('type Mutation {\n  change: String!\n}')
        sdl.contains('type Subscription {\n  changes: String!\n}')
        sdl.contains('  author: String!\n')
        sdl.contains('  pageInfo: PageInfo!\n')
        sdl.contains('  total: Int!\n')
        !sdl.contains('The API')
        !sdl.contains('Library')
        !sdl.contains('name: "class"')

        and: "the class still defines the directive"
        sdl.contains('directive @tag(name: String!) on FIELD_DEFINITION\n')
    }

    void "an annotation of a @GraphQLApi class does not change the types of the fields of its methods: #annotation"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.pagination.Connection;
            import org.jspecify.annotations.*;
            import java.util.List;

            @Introspected
            record Book(String title) {}

            ''' + annotation + '''
            @GraphQLApi
            class Api {
                @Query
                String name() { return ""; }

                @Query
                int count() { return 0; }

                @Query
                List<String> names() { return null; }

                @Query
                @GraphQLScalar("Link")
                String link() { return ""; }

                @Query
                @GraphQLId
                String id() { return ""; }

                @Query
                @NonNull String required() { return ""; }

                @Query
                Connection<Book> books() { return null; }

                @Field
                String author(@Source Book book) { return ""; }

                @Field(type = "BookConnection")
                int total(@Source Connection<Book> books) { return 0; }
            }
            ''')

        then:
        sdl.contains('''type Query {
  books: BookConnection
  count: Int!
  id: ID
  link: Link
  name: String
  names: [String]
  required: String!
}''')
        sdl.contains('  author: String\n')
        sdl.contains('  total: Int!\n')
        !sdl.contains('Url')

        where:
        annotation << ['', '@GraphQLScalar("Url")', '@GraphQLId', '@Nullable', '@NonNull']
    }

    void "an annotation of a @GraphQLApi class that has no effect is warned of: #annotation"() {
        when:
        generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLDirectiveDefinition("directive @tag repeatable on FIELD_DEFINITION")
            ''' + annotation + '''
            @GraphQLApi
            class Api {
                @Query
                String first() { return ""; }

                @Query
                String second() { return ""; }
            }
            ''')

        then: "once, with where to put it"
        List<String> warnings = warnings().findAll { it.contains("has no effect") }
        warnings.size() == (advice == null ? 0 : 1)
        advice == null || warnings[0].contains(name + " on the @GraphQLApi class test.Api has no effect, as the class is not a type of the GraphQL schema. " + advice)

        where:
        annotation                                          | name                  | advice
        '@GraphQLDescription("The API")'                    | '@GraphQLDescription' | 'Put it on the methods whose fields it describes'
        '@GraphQLDirective("@tag")'                         | '@GraphQLDirective'   | 'Put it on the methods whose fields it applies to'
        '@GraphQLDirective("@tag") @GraphQLDirective("tag")' | '@GraphQLDirective'  | 'Put it on the methods whose fields it applies to'
        '@GraphQLScalar("Url")'                             | '@GraphQLScalar'      | 'Put it on the methods whose values it maps to the scalar'
        '@GraphQLName("Library")'                           | '@GraphQLName'        | 'Name a field in the @Query, @Mutation, @Subscription or @Field of its method'
        '@Deprecated'                                       | null                  | null
        ''                                                  | null                  | null
    }

    void "the annotations of a @GraphQLApi class that is a type of the schema as well are those of the type"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @GraphQLDirectiveDefinition("directive @tag on OBJECT | FIELD_DEFINITION")
            @GraphQLDescription("A shop")
            @GraphQLName("Shop")
            @GraphQLDirective("@tag")
            @Introspected
            @GraphQLApi
            class Api {
                @Query
                Api shop() { return this; }

                public String getName() { return ""; }
            }
            ''')

        then:
        sdl.contains('type Query {\n  shop: Shop\n}')
        sdl.contains('"A shop"\ntype Shop @tag {\n  name: String\n}')
        warnings().every { !it.contains("has no effect") }
    }

    void "an invalid @GraphQLDirective of a sealed interface is not reported for its record accessors"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @GraphQLDirective("@tag(")
            sealed interface Medium permits Disc {
                String title();
                String author();
            }

            @Introspected
            record Disc(String title, String author) implements Medium {}

            @GraphQLApi
            class Api {
                @Query
                Medium medium() { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.count("Invalid @GraphQLDirective '@tag('") == 1
    }

    void "an invalid @GraphQLDirective is reported once for its element: #description"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            ''' + types + '''

            @GraphQLApi
            class Api {
                ''' + methods + '''
            }
            ''')

        then: "with the line of the element"
        def e = thrown(RuntimeException)
        e.message.count("Invalid @GraphQLDirective '@tag('") == 1
        e.message =~ /\.java:\d+: error: Invalid @GraphQLDirective '@tag\('/

        where:
        description                             | types | methods
        "a scalar of two fields"                | '@GraphQLScalar("Url") @GraphQLDirective("@tag(") class Url {}' | '@Query Url first() { return null; } @Query Url second(Url url) { return null; }'
        "a class that is an output and input"   | '@GraphQLDirective("@tag(") @Introspected record Book(String title) {}' | '@Query Book book(Book book) { return null; }'
        "a component of an output and input"    | '@Introspected record Book(@GraphQLDirective("@tag(") String title) {}' | '@Query Book book(Book book) { return null; }'
        "a component of an output"              | '@Introspected record Book(@GraphQLDirective("@tag(") String title) {}' | '@Query Book book() { return null; }'
        "a property of an output and input"     | '@Introspected class Book { private String title; @GraphQLDirective("@tag(") public String getTitle() { return title; } public void setTitle(String title) { this.title = title; } }' | '@Query Book book(Book book) { return null; }'
        "a property that two classes inherit"   | '@Introspected class Work { @GraphQLDirective("@tag(") public String getTitle() { return null; } } @Introspected class Book extends Work {} @Introspected class Song extends Work {}' | '@Query Book book() { return null; } @Query Song song() { return null; }'
    }

    void "the same invalid @GraphQLDirective is reported for each element that has it"() {
        when:
        generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @GraphQLScalar("Url") @GraphQLDirective("@tag(") class Link {}
            @GraphQLScalar("Url") @GraphQLDirective("@tag(") class Page {}

            @Introspected
            record Book(@GraphQLDirective("@tag(") String title, @GraphQLDirective("@tag(") String author) {}

            @GraphQLApi
            class Api {
                @Query
                Book book(@GraphQLDirective("@tag(") Link link, @GraphQLDirective("@tag(") Page page) { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.count("Invalid @GraphQLDirective '@tag('") == 6
    }

    void "a primitive optional inside a list, an Optional or an InputValue has the type of its value"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.InputValue;
            import java.util.List;
            import java.util.Optional;
            import java.util.OptionalDouble;
            import java.util.OptionalInt;
            import java.util.OptionalLong;

            @GraphQLApi
            class Api {
                @Query
                String search(List<OptionalInt> pages, InputValue<OptionalLong> after, Optional<OptionalDouble> score) { return ""; }

                @Query
                List<OptionalLong> totals() { return List.of(); }
            }
            ''')

        then:
        sdl.contains('search(pages: [Int], after: Long, score: Float): String')
        sdl.contains('totals: [Long]')
        !sdl.contains('input OptionalInt')
        !sdl.contains('input OptionalLong')
    }

    void "a deprecated Java type gives no @deprecated, which a type cannot have, while its deprecated members do"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            @Deprecated
            @Introspected
            record Book(String title, @Deprecated String isbn) {}

            @Deprecated
            @Introspected
            record BookInput(String title) {}

            @Deprecated
            enum Genre { FICTION, @Deprecated POETRY }

            @GraphQLApi
            class Api {
                @Query
                Book book(Genre genre) { return null; }

                @Mutation
                Book addBook(BookInput book) { return null; }
            }
            ''')

        then:
        sdl.contains('type Book {')
        sdl.contains('input BookInput {')
        sdl.contains('enum Genre {')
        sdl.contains('isbn: String @deprecated')
        sdl.contains('POETRY @deprecated')
        !sdl.contains('title: String @deprecated')

        and: "the schema is valid"
        new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING)
                .getObjectType('Book') != null
    }

    void "a dependency's type that gains a local field and a local interface is extended once, and keeps its own fields"() {
        given:
        String library = '''
                type Query { book: Book }
                type Book { title: String! }
                '''

        when:
        String sdl = withDependency(library, ['@query.book']) {
            generate('''
                package test;

                import io.micronaut.core.annotation.Introspected;
                import io.micronaut.graphql.annotation.*;

                sealed interface Item permits Book {
                    String getTitle();
                }

                @Introspected
                record Book(String title) implements Item {
                    public String getTitle() { return title; }
                }

                @GraphQLApi
                class Api {
                    @Query
                    Item item() { return null; }

                    @Field
                    String summary(@Source Book book) { return ""; }
                }
                ''')
        }

        then: "the dependency's type is extended, not declared again"
        !sdl.contains('\ntype Book')
        sdl.contains('extend type Book implements Item {\n  summary: String\n}')

        and: "merged with the dependency's schema, it keeps its field, and has the new field and the interface"
        TypeDefinitionRegistry registry = new SchemaParser().parse(library)
        registry.merge(new SchemaParser().parse(sdl))
        def book = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING).getObjectType('Book')
        book.getFieldDefinition('title') != null
        book.getFieldDefinition('summary') != null
        book.interfaces*.name == ['Item']
    }

    static final String DOCUMENTED = '''
        package test;

        import io.micronaut.core.annotation.Introspected;
        import io.micronaut.core.annotation.NonNull;
        import io.micronaut.graphql.annotation.*;
        import org.jspecify.annotations.Nullable;
        import java.util.List;

        /**
         * The genre of a book.
         *
         * @since 1.0
         */
        enum Genre {
            /** Invented stories. */
            FICTION,
            /**
             * Stories of the past, see {@link Book}.
             */
            HISTORY
        }

        /**
         * A published book, with a {@code title}.
         *
         * <p>Books are <em>immutable</em> &amp; shared.</p>
         *
         * @param id    the identifier
         * @param title the title, as in {@literal a<b>}
         * @param genre the {@link Genre genre} of the book
         * @see Author
         */
        @Introspected
        record Book(@NonNull String id, @NonNull String title, @Nullable Genre genre) {}

        /**
         * An author.
         */
        @Introspected
        class Author {
            /** The name of the author. */
            private String name;
            private int age;

            public String getName() { return name; }
            public void setName(String name) { this.name = name; }

            /**
             * @return the age of the author, in years
             */
            public int getAge() { return age; }
            public void setAge(int age) { this.age = age; }
        }

        /**
         * The data of a new book.
         *
         * @param title the title of the new book
         */
        @Introspected
        record BookInput(@NonNull String title, @Nullable Genre genre) {}

        /**
         * Something that has a title.
         */
        sealed interface Titled permits Magazine {
            /**
             * The title of the item.
             */
            String getTitle();
        }

        @Introspected
        final class Magazine implements Titled {
            public String getTitle() { return "t"; }
        }

        @GraphQLApi
        class Api {
            /**
             * Lists the books, at most {@code first}.
             *
             * @param first the number of books
             * @param genre the genre, see {@link Genre#HISTORY}
             * @return the books
             */
            @Query
            @NonNull List<@NonNull Book> books(@Nullable Integer first, @Nullable Genre genre) { return List.of(); }

            /**
             * @return the author of the books
             */
            @Query
            @Nullable Author author() { return null; }

            /** Finds anything with a title. */
            @Query
            @Nullable Titled titled() { return null; }

            /**
             * Adds a book.
             *
             * @param input the book to add
             */
            @Mutation
            @Nullable Book addBook(@NonNull BookInput input) { return null; }

            @Query
            @GraphQLDescription("Counts the books")
            int count() { return 0; }
        }
        '''

    void "documentation comments describe the types, fields, arguments and enum values of the generated schema"() {
        when:
        String sdl = generate(DOCUMENTED)

        then: "a method by its main description, or else its @return tag, and its arguments by their @param tags"
        sdl.contains('''type Query {
  "the author of the books"
  author: Author
  "Lists the books, at most `first`."
  books(
    "the number of books"
    first: Int
    "the genre, see Genre.HISTORY"
    genre: Genre
  ): [Book!]!
  "Counts the books"
  count: Int!
  "Finds anything with a title."
  titled: Titled
}''')
        sdl.contains('''type Mutation {
  "Adds a book."
  addBook(
    "the book to add"
    input: BookInput!
  ): Book
}''')

        and: "a record and its components by its main description and its @param tags, with the markup turned into text and the paragraphs kept"
        sdl.contains('''"""
A published book, with a `title`.

Books are immutable & shared.
"""
type Book {
  "the identifier"
  id: String!
  "the title, as in a<b>"
  title: String!
  "the genre of the book"
  genre: Genre
}''')

        and: "a property by the comment of its field, or of its getter"
        sdl.contains('"An author."\ntype Author {')
        sdl.contains('  "The name of the author."\n  name: String\n')
        sdl.contains('  "the age of the author, in years"\n  age: Int!\n')

        and: "an enum and its values"
        sdl.contains('''"The genre of a book."
enum Genre {
  "Invented stories."
  FICTION
  "Stories of the past, see Book."
  HISTORY
}''')

        and: "an input type and its fields built through the constructor"
        sdl.contains('''"The data of a new book."
input BookInput {
  "the title of the new book"
  title: String!
  genre: Genre
}''')

        and: "an interface and its fields"
        sdl.contains('''"Something that has a title."
interface Titled {
  "The title of the item."
  title: String
}''')

        and: "the generated schema is valid, and has the descriptions"
        def schema = buildSchema(sdl)
        schema.getObjectType("Book").description == "A published book, with a `title`.\n\nBooks are immutable & shared."
        schema.getObjectType("Book").getFieldDefinition("title").description == "the title, as in a<b>"
        schema.queryType.getFieldDefinition("books").getArgument("first").description == "the number of books"
    }

    void "Java's @Deprecated takes its reason from the @deprecated tag of the documentation comment: descriptions #option"() {
        given:
        options[Descriptions.OPTION] = option

        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            enum Genre {
                FICTION,
                /**
                 * Stories of the past.
                 *
                 * @deprecated Use FICTION
                 */
                @Deprecated
                HISTORY
            }

            @Introspected
            record Book(String title, int pages) {
                /**
                 * @return the pages
                 * @deprecated Count the words
                 */
                @Override
                @Deprecated
                public int pages() {
                    return pages;
                }
            }

            @GraphQLApi
            class Api {
                /**
                 * Lists the books.
                 *
                 * @return the books
                 * @deprecated Use {@code books}, which pages them
                 */
                @Query
                @Deprecated
                java.util.List<Book> allBooks() { return null; }

                @Query
                @Deprecated
                Genre genre() { return null; }
            }
            ''')

        then:
        sdl.contains("allBooks: [Book] @deprecated${reason('Use `books`, which pages them')}")
        sdl.contains("genre: Genre @deprecated\n")
        sdl.contains("HISTORY @deprecated${reason('Use FICTION')}")
        sdl.contains("pages: Int! @deprecated${reason('Count the words')}")
        buildSchema(sdl).queryType.getFieldDefinition("allBooks").deprecated

        where:
        option << [Descriptions.JAVADOC, Descriptions.NONE]
    }

    private String reason(String text) {
        options[Descriptions.OPTION] == Descriptions.NONE ? "" : "(reason: \"${text}\")"
    }

    void "@GraphQLDescription takes precedence over the documentation comment"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.*;
            import org.jspecify.annotations.Nullable;
            import java.util.List;

            /** Javadoc of the genre. */
            @GraphQLDescription("Annotated genre")
            enum Genre {
                /** Javadoc of the value. */
                @GraphQLDescription("Annotated value")
                FICTION
            }

            /**
             * Javadoc of the book.
             *
             * @param title javadoc of the title
             */
            @Introspected
            @GraphQLDescription("Annotated book")
            record Book(@GraphQLDescription("Annotated title") @NonNull String title, @Nullable Genre genre) {}

            /**
             * Javadoc of the input.
             *
             * @param title javadoc of the input title
             */
            @Introspected
            @GraphQLDescription("Annotated input")
            record BookInput(@GraphQLDescription("Annotated input title") @NonNull String title) {}

            @GraphQLApi
            class Api {
                /**
                 * Javadoc of books.
                 *
                 * @param first javadoc of first
                 */
                @Query
                @GraphQLDescription("Annotated books")
                @NonNull List<@NonNull Book> books(@GraphQLDescription("Annotated first") @Nullable Integer first) { return List.of(); }

                /**
                 * Javadoc of addBook.
                 *
                 * @param input javadoc of input
                 */
                @Mutation
                @GraphQLDescription("Annotated addBook")
                @Nullable Book addBook(@GraphQLDescription("Annotated input argument") @NonNull BookInput input) { return null; }
            }
            ''')

        then:
        !sdl.toLowerCase().contains("javadoc")
        sdl.contains('"Annotated genre"\nenum Genre {\n  "Annotated value"\n  FICTION\n}')
        sdl.contains('"Annotated book"\ntype Book {\n  "Annotated title"\n  title: String!')
        sdl.contains('"Annotated input"\ninput BookInput {\n  "Annotated input title"\n  title: String!\n}')
        sdl.contains('  "Annotated books"\n  books(\n    "Annotated first"\n    first: Int\n  ): [Book!]!')
        sdl.contains('  "Annotated addBook"\n  addBook(\n    "Annotated input argument"\n    input: BookInput!\n  ): Book')
    }

    void "the descriptions option set to none leaves the documentation comments out of the schema"() {
        given:
        options[Descriptions.OPTION] = Descriptions.NONE

        when:
        String sdl = generate(DOCUMENTED)

        then: "only @GraphQLDescription describes the schema"
        sdl.count('"') == 2
        sdl.contains('  "Counts the books"\n  count: Int!')
        sdl.contains('type Query {\n  author: Author\n  books(first: Int, genre: Genre): [Book!]!')
    }

    void "a descriptions option that is neither javadoc nor none fails the build"() {
        given:
        options[Descriptions.OPTION] = "kdoc"

        when:
        generate(DOCUMENTED)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The annotation processor option micronaut.graphql.schema.descriptions is kdoc, which is none of javadoc and none")
    }

    void "a multi-line description is a block string on lines of its own, and a single line one, which may end with a quote, an escaped string"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                /**
                 * Says hello.
                 *
                 * <p>Politely, with {@code """quotes"""}.
                 */
                @Query
                String hello() { return "hi"; }

                /**
                 * Says "bye"
                 */
                @Query
                String bye() { return "bye"; }
            }
            ''')

        then:
        sdl.contains('''type Query {
  "Says \\"bye\\""
  bye: String
  """
  Says hello.

  Politely, with `\\"""quotes\\"""`.
  """
  hello: String
}''')
        def schema = buildSchema(sdl)
        schema.queryType.getFieldDefinition("hello").description == 'Says hello.\n\nPolitely, with `"""quotes"""`.'
        schema.queryType.getFieldDefinition("bye").description == 'Says "bye"'
    }

    void "a one-line description that ends with a backslash keeps it, escaped"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                /**
                 * The root directory, C:\\
                 */
                @Query
                String root() { return "C:\\\\"; }
            }
            ''')

        then: "the backslash is escaped, so that it cannot escape the closing quote"
        sdl.contains('''  "The root directory, C:\\\\"
  root: String''')

        and: "the schema parses, and the description keeps its final backslash"
        buildSchema(sdl).queryType.getFieldDefinition("root").description == 'The root directory, C:\\'
    }

    /**
     * Compiles with a dependency on the classpath that has the given SDL and resolver bindings,
     * as a library built with the processor has: the class that describes its module.
     */
    private <T> T withDependency(String sdl, List<String> bindings, Closure<T> build) {
        return withDependency(sdl, bindings, "graphql/library.graphqls", build)
    }

    private <T> T withDependency(String sdl, List<String> bindings, String sdlPath, Closure<T> build) {
        Path library = Files.createTempDirectory(libraryDir, "graphql-library")
        Path source = library.resolve("GraphQLModule_dependency.java")
        Files.writeString(source, """
            package io.micronaut.graphql.generated;

            import io.micronaut.graphql.annotation.GraphQLModule;

            @GraphQLModule(name = "the dependency", files = ${literal(sdlPath)}, chunks = 1, schema = ${literal(sdl)},
                    bindings = {${bindings.collect { literal(it) }.join(", ")}})
            public final class GraphQLModule_dependency {}
            """)
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path"), source.toString())
        assert result == 0
        Files.delete(source)
        classpath << library
        try {
            return build.call()
        } finally {
            classpath.remove(library)
        }
    }

    private static String inputField(TypeDefinitionRegistry registry, String type, String name) {
        def input = registry.getType(type, graphql.language.InputObjectTypeDefinition).orElseThrow()
        def field = input.inputValueDefinitions.find { it.name == name }
        return field.name + ": " + AstPrinter.printAst(field.type) + (field.defaultValue == null ? "" : " = " + AstPrinter.printAst(field.defaultValue))
    }

    /**
     * @return a module with members of its API, and types to declare wildcards of
     */
    private static String wildcards(String members) {
        return """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import graphql.execution.DataFetcherResult;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.InputValue;
            import io.micronaut.graphql.pagination.Connection;
            import org.jspecify.annotations.NonNull;
            import org.jspecify.annotations.NullMarked;
            import org.jspecify.annotations.Nullable;
            import org.reactivestreams.Publisher;
            import reactor.core.publisher.Flux;
            import reactor.core.publisher.Mono;
            import java.util.List;
            import java.util.Map;
            import java.util.Optional;
            import java.util.Set;
            import java.util.concurrent.CompletableFuture;
            import java.util.concurrent.CompletionStage;

            enum Genre { FICTION, HISTORY }

            @Introspected
            class Shelf {
                private String name;
                public String getName() { return name; }
                public void setName(String name) { this.name = name; }
            }

            sealed interface Media permits Film, Podcast {}

            @Introspected
            record Film(String title) implements Media {}

            @Introspected
            record Podcast(int minutes) implements Media {}

            @Introspected
            record Library(List<? extends Genre> genres, List<? extends List<? extends Shelf>> shelves) {}

            @Introspected
            record Box<T>(T value) {}

            @Introspected
            record Boxes<T>(List<? extends T> values) {}

            @GraphQLScalar("Point")
            class Point {}

            interface Events<M, T> extends Publisher<T> {}

            class Later<M, T> extends CompletableFuture<T> {}

            @GraphQLApi
            class Api {
                ${members}
            }
            """
    }

    private static graphql.schema.GraphQLSchema buildSchema(String sdl) {
        return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), RuntimeWiring.MOCKED_WIRING)
    }

    private static String literal(String text) {
        return '"' + text.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n") + '"'
    }

    /**
     * @return the schema that the compilation of the source generated, or null if it generated none
     */
    private String generate(String source) {
        def publicType = source =~ /public\s+(?:final\s+|abstract\s+)*(?:class|record|interface|enum)\s+(\w+)/
        def anyType = source =~ /(?:class|record|interface|enum)\s+(\w+)/
        def packageName = source =~ /package\s+([\w.]+)\s*;/
        String simpleName = publicType.find() ? publicType.group(1) : (anyType.find() ? anyType.group(1) : "Api")
        String className = (packageName.find() ? packageName.group(1) + "." : "") + simpleName
        def files = newJavaParser().generate(className, source)
        JavaFileObject file = files.find { it.toUri().toString().matches(".*/META-INF/micronaut/graphql/generated/[^/]+/schema\\.graphqls") }
        String sdl = file?.getCharContent(true)?.toString()
        if (sdl != null) {
            // the class generated for the module builds the definitions of the generated schema
            GeneratedGraphQLModule module = GeneratedModules.load(files)
            int index = module.files().findIndexOf { it.startsWith("META-INF/micronaut/graphql/generated/") }
            assert AstPrinter.printAst(new Document(module.definitions()[index].toList())) ==
                    AstPrinter.printAst(new Document(GeneratedModuleWriter.parse(sdl)))
        }
        return sdl
    }

    /**
     * Compiles a class of a library, which the compilations of the test then have on their classpath.
     */
    private void compileLibrary(String simpleName, String source) {
        Path library = Files.createTempDirectory(libraryDir, "library")
        Path file = library.resolve(simpleName + ".java")
        Files.writeString(file, source)
        assert ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path"), file.toString()) == 0
        Files.delete(file)
        classpath << library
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
        }
        return lastParser
    }
}
