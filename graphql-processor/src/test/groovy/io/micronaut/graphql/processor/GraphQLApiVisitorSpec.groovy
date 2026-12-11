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
        "a batched root method"         | '@Query @Batched String author() { return ""; }'                           | "@Batched applies only to @Field methods"
        "a batched method with a value" | '@Field @Batched String author(@Source java.util.List<Book> books) { return ""; }' | "A @Batched method must return a Map from each object to its value"
        "a batched method argument"     | '@Field @Batched java.util.List<String> author(@Source java.util.List<Book> books, String style) { return null; }' | "A @Batched method takes no field arguments"
        "a subscription without stream" | '@Subscription Book added() { return null; }'                              | "A @Subscription method must return a Publisher"
        "two root annotations"          | '@Query @Mutation Book book() { return null; }'                            | "A method can have only one of @Query, @Mutation, @Subscription and @Field"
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
