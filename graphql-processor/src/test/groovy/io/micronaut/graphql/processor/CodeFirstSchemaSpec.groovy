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
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.context.ApplicationContext
import spock.lang.TempDir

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
  """Lists the books"""
  books(first: Int, genre: Genre): [Book!]!
  search(text: String!): [SearchResult]
}''')
        sdl.contains('''type Mutation {
  addBook(input: BookInput!): Book!
}''')
        sdl.contains('''type Subscription {
  bookAdded: Book!
}''')
        sdl.contains('''"""A published book"""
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
        sdl.contains('''"""The genre of a book"""
enum Genre {
  FICTION
  HISTORY @deprecated
  SCIENCE_FICTION
}''')
        sdl.contains('''input BookInput {
  "The title" title: String!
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
        "an array of single values later" | '@Query reactor.core.publisher.Mono<String>[] titles() { return null; }' | "The field Query.titles element has the type reactor.core.publisher.Mono, which is not sealed"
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
            import io.micronaut.graphql.binding.InputValue;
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
            import io.micronaut.graphql.binding.InputValue;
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
            }
            ''')

        then:
        sdl.contains('names: [String]!')
        sdl.contains('books: [Book]!')
        sdl.contains('counts: [Int]!')
        sdl.contains('nested: [[String]!]!')
        sdl.contains('ids: [ID]!')
        sdl.contains('wrapped: [String]\n')
        sdl.contains('notes: [String]!')
    }

    void "an ignored InputValue component need not be nullable"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.binding.InputValue;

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
        sdl.contains('type BookEdge {\n  node: Book!\n  """The old cursor"""\n  cursor: String! @deprecated(reason: "Use the new cursor")\n}')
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

                @GraphQLDirective("@key(fields: \\"id\\")")
                @Introspected
                record Product(@GraphQLId String id,
                               Money price,
                               Duration ttl,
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
            import io.micronaut.graphql.binding.InputValue;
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

    void "a nested class is named by its own simple name, as the runtime resolves it, not by its binary name"() {
        when:
        String sdl = generate('''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;

            class Library {
                @Introspected
                record Shelf(String label, Genre genre) {}

                enum Genre { NOVEL, POETRY }

                @Introspected
                record Filter(String label) {}
            }

            @GraphQLApi
            class Api {
                @Query
                Library.Shelf shelf(Library.Filter filter) { return null; }
            }
            ''')

        then:
        !sdl.contains('$')
        sdl.contains("shelf(filter: FilterInput): Shelf")
        sdl.contains("type Shelf {")
        sdl.contains("genre: Genre")
        sdl.contains("enum Genre {")
        sdl.contains("input FilterInput {")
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

        then:
        def e = thrown(RuntimeException)
        e.message.contains("key")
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
        sdl.contains('''"""A medium"""
interface Media @tag(name: "type") {
  title: String
  """The author"""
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
  """Its own"""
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
  """the author of the books"""
  author: Author
  """Lists the books, at most `first`."""
  books("the number of books" first: Int, "the genre, see Genre.HISTORY" genre: Genre): [Book!]!
  """Counts the books"""
  count: Int!
  """Finds anything with a title."""
  titled: Titled
}''')
        sdl.contains('''type Mutation {
  """Adds a book."""
  addBook("the book to add" input: BookInput!): Book
}''')

        and: "a record and its components by its main description and its @param tags, with the markup turned into text and the paragraphs kept"
        sdl.contains('''"""
A published book, with a `title`.

Books are immutable & shared.
"""
type Book {
  """the identifier"""
  id: String!
  """the title, as in a<b>"""
  title: String!
  """the genre of the book"""
  genre: Genre
}''')

        and: "a property by the comment of its field, or of its getter"
        sdl.contains('"""An author."""\ntype Author {')
        sdl.contains('  """The name of the author."""\n  name: String\n')
        sdl.contains('  """the age of the author, in years"""\n  age: Int!\n')

        and: "an enum and its values"
        sdl.contains('''"""The genre of a book."""
enum Genre {
  """Invented stories."""
  FICTION
  """Stories of the past, see Book."""
  HISTORY
}''')

        and: "an input type and its fields built through the constructor"
        sdl.contains('''"""The data of a new book."""
input BookInput {
  "the title of the new book" title: String!
  genre: Genre
}''')

        and: "an interface and its fields"
        sdl.contains('''"""Something that has a title."""
interface Titled {
  """The title of the item."""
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
        sdl.contains('"""Annotated genre"""\nenum Genre {\n  """Annotated value"""\n  FICTION\n}')
        sdl.contains('"""Annotated book"""\ntype Book {\n  """Annotated title"""\n  title: String!')
        sdl.contains('"""Annotated input"""\ninput BookInput {\n  "Annotated input title" title: String!\n}')
        sdl.contains('  """Annotated books"""\n  books("Annotated first" first: Int): [Book!]!')
        sdl.contains('  """Annotated addBook"""\n  addBook("Annotated input argument" input: BookInput!): Book')
    }

    void "the descriptions option set to none leaves the documentation comments out of the schema"() {
        given:
        options[Descriptions.OPTION] = Descriptions.NONE

        when:
        String sdl = generate(DOCUMENTED)

        then: "only @GraphQLDescription describes the schema"
        sdl.count('"') == 6
        sdl.contains('  """Counts the books"""\n  count: Int!')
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

    void "a multi-line description, and one that ends with a quote, are block strings on lines of their own"() {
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
  """
  Says "bye"
  """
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

    void "a one-line description that ends with a backslash keeps it, as a block string on lines of its own"() {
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

        then: "the closing quotes are on a line of their own, which the backslash cannot escape"
        sdl.contains('''  """
  The root directory, C:\\
  """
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

    /**
     * @return a module with members of its API, and types to declare wildcards of
     */
    private static String wildcards(String members) {
        return """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.annotation.*;
            import io.micronaut.graphql.binding.InputValue;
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
        JavaFileObject file = newJavaParser().generate(className, source)
                .find { it.toUri().toString().matches(".*/META-INF/micronaut/graphql/generated/[^/]+/schema\\.graphqls") }
        return file?.getCharContent(true)?.toString()
    }

    @Override
    protected JavaParser newJavaParser() {
        Map<String, String> processorOptions = new LinkedHashMap<>(options)
        List<Path> libraries = new ArrayList<>(classpath)
        return new JavaParser() {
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
    }
}
