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
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.core.annotation.AnnotatedElement
import io.micronaut.graphql.client.interceptor.PreparedClient
import io.micronaut.graphql.client.interceptor.PreparedOperation
import io.micronaut.http.client.HttpVersionSelection
import io.micronaut.http.client.annotation.Client
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ExecutableMethod
import io.micronaut.serde.config.naming.PropertyNamingStrategy
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Unroll

import java.nio.file.Files
import java.nio.file.Path
import javax.tools.Diagnostic

class GraphQLClientVisitorSpec extends AbstractTypeElementSpec {

    static final String SCHEMA = '''
        type Query {
            books: [Book!]!
            book(id: ID!): Book
            search(title: String, genre: Genre = FICTION, first: Int): [Book!]!
            library: Library
            tagged(tags: [String], counts: [Int], required: [Int!]): [Book!]!
        }
        type Library { book(id: ID!): Book }
        type Mutation {
            addBook(input: BookInput!): Book!
            tagBooks(tags: TagsInput, label: LabelInput): [Book!]!
        }
        type Subscription {
            ticks(count: Int!): Int!
        }
        type Book {
            id: ID!
            title: String!
            pages: Int
            year: Int!
            genre: Genre!
            author: Author!
            rating: Float
        }
        type Author { name: String! }
        enum Genre { FICTION HISTORY }
        input BookInput { title: String! pages: Int genre: Genre! }
        input TagsInput { values: [String] }
        input LabelInput { values: String }
        '''

    static final String TYPES = '''
        package test;

        import io.micronaut.serde.annotation.Serdeable;
        import org.jspecify.annotations.Nullable;

        enum Genre { FICTION, HISTORY }

        @Serdeable
        record Author(String name) {}

        @Serdeable
        record Book(String id, String title, @Nullable Integer pages, Genre genre, Author author) {}

        @Serdeable
        record Title(String title) {}

        @Serdeable
        record BookInput(String title, @Nullable Integer pages, Genre genre) {}
        '''

    static final String METHODS = '''
        @GraphQLOperation("{ books { title } }")
        java.util.List<Title> books();

        @GraphQLOperation("query ($id: ID!) { book(id: $id) { id title pages genre author { name } } }")
        @Nullable Book book(String id);

        @GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { title } }")
        Title addBook(BookInput input);

        @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
        org.reactivestreams.Publisher<Integer> ticks(int count);
        '''

    @TempDir
    Path clientDir

    // the parser of the last compilation, whose diagnostics have the warnings
    JavaParser lastParser

    // whether the compiler is passed the option of the client directory
    boolean clientDirOption = true

    void setup() {
        Files.writeString(clientDir.resolve("schema.graphqls"), SCHEMA)
    }

    void "javac reads the client directory from its processor option, not from a system property"() {
        given: "a system property, as another compilation of the build's JVM may set, but no option"
        clientDirOption = false
        System.setProperty(GraphQLClientVisitor.CLIENT_DIR_OPTION, clientDir.toString())

        when:
        build(METHODS)

        then: "the directory is the default one of the project, which has no schema"
        RuntimeException e = thrown()
        !e.message.contains(clientDir.toString())

        cleanup:
        System.clearProperty(GraphQLClientVisitor.CLIENT_DIR_OPTION)
    }

    void "the operation of each method is compiled into the client"() {
        when:
        BeanDefinition<?> definition = build(METHODS + '''
            @GraphQLOperation("query ($id: ID!) { book(id: $id) { author { name } } }")
            @GraphQLPath("book.author")
            @Nullable Author author(@GraphQLVariable("id") String bookId, boolean ignored);

            @GraphQLOperation("query ($title: String, $genre: Genre = FICTION) { search(title: $title, genre: $genre) { title } }")
            reactor.core.publisher.Flux<Title> search(@Nullable String title, @Nullable Genre genre);

            @GraphQLOperation("{ books { title } book(id: 1) { title } }")
            GraphQLResponse<java.util.Map<String, Object>> both();
            '''.replace("boolean ignored", "@GraphQLVariable(\"id\") String bookId2").replace(", @GraphQLVariable(\"id\") String bookId2", ""))

        then:
        prepared(definition, "books").stringValue(PreparedOperation, "document").get() == "{ books { title } }"
        prepared(definition, "books").stringValue(PreparedOperation, "type").get() == "query"
        prepared(definition, "books").stringValues(PreparedOperation, "path") == ["books"] as String[]
        !prepared(definition, "books").booleanValue(PreparedOperation, "elements").orElse(false)
        prepared(definition, "book").stringValues(PreparedOperation, "variables") == ["id"] as String[]
        prepared(definition, "addBook").stringValue(PreparedOperation, "type").get() == "mutation"
        prepared(definition, "ticks").stringValue(PreparedOperation, "type").get() == "subscription"
        prepared(definition, "author").stringValues(PreparedOperation, "path") == ["book", "author"] as String[]
        prepared(definition, "author").stringValues(PreparedOperation, "variables") == ["id"] as String[]
        prepared(definition, "search").booleanValue(PreparedOperation, "elements").get()
        prepared(definition, "search").stringValues(PreparedOperation, "defaulted") == ["genre"] as String[]
        prepared(definition, "both").stringValues(PreparedOperation, "path").length == 0
    }

    void "the client records the digest of its schema: that of the digests of the files, whatever their names"() {
        given: "the schema in two files of a directory, beside one that is no schema file"
        Path service = Files.createDirectory(clientDir.resolve("service"))
        Files.writeString(service.resolve("a.graphqls"), SCHEMA)
        Files.writeString(service.resolve("b.gqls"), "extend type Query { more: String }")
        Files.writeString(service.resolve("notes.txt"), "no schema")
        List<String> digests = [SCHEMA, "extend type Query { more: String }"].collect { ModuleWriter.sha256(it) }.sort()

        expect:
        build(METHODS).stringValue(PreparedClient, "schemaSha256").get() == ModuleWriter.sha256(ModuleWriter.sha256(SCHEMA))
        build(METHODS, 'schema = "service"').stringValue(PreparedClient, "schemaSha256").get() == ModuleWriter.sha256(digests.join("\n"))
        build(METHODS, 'schema = ""').stringValue(PreparedClient, "schemaSha256").isEmpty()
    }

    void "a document file with several operations runs the named one"() {
        given:
        Files.writeString(clientDir.resolve("library.graphql"), '''
            query BookById($id: ID!) { book(id: $id) { ...BookFields } }
            query Titles { books { title } }
            fragment BookFields on Book { id title pages genre author { name } }
            ''')

        when:
        BeanDefinition<?> definition = build('''
            @GraphQLOperation(documentName = "library", operationName = "BookById")
            @Nullable Book book(String id);
            ''')

        then:
        prepared(definition, "book").stringValue(PreparedOperation, "operationName").get() == "BookById"
        prepared(definition, "book").stringValue(PreparedOperation, "document").get().contains("fragment BookFields")
    }

    void "a @Client beside @GraphQLClient keeps its members and gets the id of @GraphQLClient: #id"() {
        when:
        BeanDefinition<?> definition = buildClient("@GraphQLClient($id, schema = \"\") @Client(path = \"/api\", plaintextMode = HttpVersionSelection.PlaintextMode.H2C, alpnModes = \"h2\")", "")

        then:
        [definition, definition.getRequiredMethod("books")].every {
            it.stringValue(Client).get() == expected && it.stringValue(Client, "id").get() == expected
                    && it.stringValue(Client, "path").get() == "/api"
                    && it.enumValue(Client, "plaintextMode", HttpVersionSelection.PlaintextMode).get() == HttpVersionSelection.PlaintextMode.H2C
                    && it.stringValues(Client, "alpnModes") == ["h2"] as String[]
        }

        where:
        id                          || expected
        'value = "library"'         || "library"
        'id = "library"'            || "library"
        'value = "\${library.url}"' || "\${library.url}"
    }

    void "a @Client that names the service of @GraphQLClient compiles"() {
        expect:
        buildClient('@GraphQLClient(value = "library", schema = "") @Client("library")', '@Client(id = "library", path = "/api")')
                .getRequiredMethod("books").stringValue(Client, "path").get() == "/api"
    }

    void "a @Client that names another service than @GraphQLClient fails the build"() {
        when:
        buildClient('@GraphQLClient(value = "library", schema = "") ' + onInterface, onMethod)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@GraphQLClient sends the operations to library, but the @Client beside it names other")

        where:
        onInterface              | onMethod
        '@Client(id = "other")'  | ""
        '@Client("other")'       | ""
        ""                       | '@Client("other")'
    }

    void "the configuration of @GraphQLClient or of a @Client beside it configures the client: #onGraphQLClient #onInterface #onMethod"() {
        when:
        BeanDefinition<?> definition = buildClient("@GraphQLClient(value = \"library\", schema = \"\" $onGraphQLClient) $onInterface", onMethod)

        then:
        definition.getRequiredMethod("books").stringValue(Client, "configuration").get() == "test.ConfigA"

        where:
        onGraphQLClient              | onInterface                              | onMethod
        ", configuration = ConfigA.class" | ""                                  | ""
        ""                           | "@Client(configuration = ConfigA.class)" | ""
        ""                           | ""                                       | "@Client(configuration = ConfigA.class)"
        ", configuration = ConfigA.class" | "@Client(path = \"/api\")"          | ""
        ", configuration = ConfigA.class" | ""                                  | "@Client(path = \"/api\")"
        ", configuration = ConfigA.class" | "@Client(\"library\")"              | ""
        ", configuration = ConfigA.class" | ""                                  | "@Client(\"library\")"
        ", configuration = ConfigA.class" | "@Client(configuration = ConfigA.class)" | ""
        ", configuration = ConfigA.class" | ""                                  | "@Client(configuration = ConfigA.class)"
    }

    void "a @Client beside @GraphQLClient with another configuration class fails the build: #onInterface #onMethod"() {
        when:
        buildClient('@GraphQLClient(value = "library", schema = "", configuration = ConfigA.class) ' + onInterface, onMethod)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@GraphQLClient configures the HTTP client with test.ConfigA, but the @Client beside it with test.ConfigB")

        where:
        onInterface                              | onMethod
        "@Client(configuration = ConfigB.class)" | ""
        ""                                       | "@Client(configuration = ConfigB.class)"
    }

    private BeanDefinition<?> buildClient(String onInterface, String onMethod) {
        buildBeanDefinition('test.HttpLibraryClient$Intercepted', """
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.http.client.HttpVersionSelection;
            import io.micronaut.http.client.annotation.Client;

            class ConfigA extends io.micronaut.http.client.DefaultHttpClientConfiguration {
            }

            class ConfigB extends ConfigA {
            }

            $onInterface
            interface HttpLibraryClient {
                $onMethod
                @GraphQLOperation("{ books { title } }")
                java.util.List<java.util.Map<String, Object>> books();
            }
            """)
    }

    void "a client without a schema checks the variables"() {
        when:
        BeanDefinition<?> definition = build('''
            @GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }")
            Title book(String id);
            ''', 'schema = ""')

        then:
        prepared(definition, "book").stringValues(PreparedOperation, "path") == ["book"] as String[]

        when:
        build('''
            @GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }")
            Title book(String isbn);
            ''', 'schema = ""')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The parameter isbn of LibraryClient.book binds the variable \$isbn, which the operation does not declare")
    }

    void "a subscription of a client without a schema that returns an array of publishers fails the build"() {
        when:
        build('''
            @GraphQLOperation("subscription { ticks }")
            reactor.core.publisher.Flux<String>[] ticks();
            ''', 'schema = ""')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The operation of LibraryClient.ticks is a subscription, so the method returns a Publisher")
    }

    void "review: meta-fields, defaulted variables, optional input properties and maps of objects compile"() {
        when:
        BeanDefinition<?> definition = build(METHODS + '''
            @GraphQLOperation("{ __schema { queryType { name } } }")
            SchemaInfo schemaInfo();

            @GraphQLOperation("query ($n: String!) { __type(name: $n) { name } }")
            @GraphQLPath("__type.name")
            @Nullable String typeName(String n);

            @GraphQLOperation("subscription ($count: Int! = 10) { ticks(count: $count) }")
            org.reactivestreams.Publisher<Integer> tenTicks(@Nullable Integer count);

            @GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { title } }")
            Title addOptional(OptionalInput input);

            @GraphQLOperation("{ book(id: 1) { title } }")
            java.util.@Nullable Map<String, Object> bookMap();
            ''')

        then:
        prepared(definition, "schemaInfo").stringValues(PreparedOperation, "path") == ["__schema"] as String[]
        prepared(definition, "typeName").stringValues(PreparedOperation, "path") == ["__type", "name"] as String[]
        prepared(definition, "tenTicks").stringValues(PreparedOperation, "defaulted") == ["count"] as String[]
        prepared(definition, "addOptional")
        prepared(definition, "bookMap").stringValues(PreparedOperation, "path") == ["book"] as String[]
    }

    void "review: a client without a schema takes a nullable parameter for a variable with a default"() {
        when:
        BeanDefinition<?> definition = build('''
            @GraphQLOperation("subscription ($count: Int! = 10) { ticks(count: $count) }")
            org.reactivestreams.Publisher<Integer> tenTicks(@Nullable Integer count);
            ''', 'schema = ""')

        then:
        prepared(definition, "tenTicks").stringValues(PreparedOperation, "defaulted") == ["count"] as String[]
    }

    void "review: @JsonValue wrappers of scalars, and fields that every conditional occurrence selects, compile"() {
        when:
        BeanDefinition<?> definition = build(METHODS + '''
            @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
            org.reactivestreams.Publisher<Integer> countTicks(Count count);

            @GraphQLOperation("query ($a: Boolean!, $b: Boolean!) { book(id: 1) @include(if: $a) { year } book(id: 1) @include(if: $b) { title year } }")
            @GraphQLPath("book")
            @Nullable Year either(boolean a, boolean b);

            @GraphQLOperation("query ($first: Int) { search(first: $first) { title } }")
            java.util.List<Title> firstBooks(MaybeCount first);

            @GraphQLOperation("query ($a: Boolean!, $b: Boolean!) { book(id: 1) @include(if: $a) { author { name } author { __typename } } book(id: 1) @include(if: $b) { author { name } } }")
            @GraphQLPath("book")
            @Nullable WithAuthor grouped(boolean a, boolean b);

            @GraphQLOperation("query ($show: Boolean!) { library @include(if: $show) { book(id: 1) { author { name } } book(id: 1) { author { __typename } } } }")
            @Nullable LibraryView library(boolean show);

            @GraphQLOperation("query ($show: Boolean!) { book(id: 1) @include(if: $show) { author { name } author { __typename } } }")
            @GraphQLPath("book")
            @Nullable WithAuthor shared(boolean show);

            @GraphQLOperation("query ($show: Boolean!) { book(id: 1) @include(if: $show) { ... on Book { author { name } } author { __typename } } }")
            @GraphQLPath("book")
            @Nullable WithAuthor sharedFragment(boolean show);

            @GraphQLOperation("query ($show: Boolean!) { book(id: 1) { year @include(if: $show) year @skip(if: $show) } }")
            @GraphQLPath("book")
            @Nullable Year complementary(boolean show);

            @GraphQLOperation("query ($id: ID!, $title: String) { book(id: $id) { title } search(title: $title) { title } }")
            GraphQLResponse<java.util.Map<String, Object>> scalars(long id, @Nullable Genre title);

            @GraphQLOperation("query ($first: Int! = 10) { search(first: $first) { title } }")
            java.util.List<Title> firstDefaulted(java.util.OptionalInt first);

            @GraphQLOperation("query ($first: Int) { search(first: $first) { title } }")
            java.util.List<Title> firstNullable(java.util.OptionalInt first);

            @GraphQLOperation("query ($title: String, $first: Int = 10) { search(title: $title, first: $first) { title } }")
            java.util.List<Title> inputValues(io.micronaut.graphql.InputValue<String> title,
                                              io.micronaut.graphql.InputValue<Integer> first);

            @GraphQLOperation("query ($tags: [String]) { tagged(tags: $tags) { title } }")
            java.util.List<Title> inputValueList(io.micronaut.graphql.InputValue<java.util.List<String>> tags);

            @GraphQLOperation("mutation ($tags: TagsInput, $label: LabelInput) { tagBooks(tags: $tags, label: $label) { title } }")
            java.util.List<Title> inputValueFields(io.micronaut.graphql.InputValue<TagsPatch> tags, LabelPatch label);

            @GraphQLOperation("query ($first: Int!) { search(first: $first) { title } }")
            java.util.List<Title> firstCoded(Code first);

            @GraphQLOperation("query ($counts: [Int], $tags: [String]) { tagged(counts: $counts, tags: $tags) { title } }")
            java.util.List<Title> optionalElements(java.util.List<java.util.OptionalInt> counts,
                                                   java.util.List<java.util.Optional<String>> tags);

            @GraphQLOperation("query ($counts: [Int]) { tagged(counts: $counts) { title } }")
            java.util.List<Title> optionalArray(java.util.OptionalInt[] counts);
            ''')

        then:
        prepared(definition, "countTicks").stringValues(PreparedOperation, "variables") == ["count"] as String[]
        prepared(definition, "either").stringValues(PreparedOperation, "path") == ["book"] as String[]
        prepared(definition, "firstBooks").stringValues(PreparedOperation, "variables") == ["first"] as String[]
        prepared(definition, "grouped").stringValues(PreparedOperation, "path") == ["book"] as String[]
        prepared(definition, "library").stringValues(PreparedOperation, "path") == ["library"] as String[]
        prepared(definition, "shared").stringValues(PreparedOperation, "path") == ["book"] as String[]
        prepared(definition, "sharedFragment").stringValues(PreparedOperation, "path") == ["book"] as String[]
        prepared(definition, "complementary").stringValues(PreparedOperation, "path") == ["book"] as String[]
        prepared(definition, "scalars").stringValues(PreparedOperation, "variables") == ["id", "title"] as String[]
        prepared(definition, "firstDefaulted").stringValues(PreparedOperation, "defaulted") == ["first"] as String[]
        prepared(definition, "firstNullable").stringValues(PreparedOperation, "variables") == ["first"] as String[]
        prepared(definition, "inputValues").stringValues(PreparedOperation, "variables") == ["title", "first"] as String[]
        prepared(definition, "inputValueList").stringValues(PreparedOperation, "variables") == ["tags"] as String[]
        prepared(definition, "inputValueFields").stringValues(PreparedOperation, "variables") == ["tags", "label"] as String[]
        prepared(definition, "firstCoded").stringValues(PreparedOperation, "variables") == ["first"] as String[]
        prepared(definition, "optionalElements").stringValues(PreparedOperation, "variables") == ["counts", "tags"] as String[]
        prepared(definition, "optionalArray").stringValues(PreparedOperation, "variables") == ["counts"] as String[]
    }

    @Unroll
    void "review: a fragment that spreads itself fails the build of a client without a schema, #description"() {
        when:
        build(methods, 'schema = ""')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The fragment " + fragment + " of the document of LibraryClient.")
        e.message.contains("spreads itself")

        where:
        description      | fragment | methods
        "at the root"    | "Q"      | '@GraphQLOperation("query { ...Q } fragment Q on Query { book(id: 1) { title } ...Q }") Title book();'
        "along the path" | "A"      | '@GraphQLOperation("query { book(id: 1) { ...A } } fragment A on Book { title ...A }") @GraphQLPath("book.title") String title();'
        "in a returned field" | "A" | '@GraphQLOperation("query { book(id: 1) { ...A } } fragment A on Book { title ...B } fragment B on Book { id ...A }") Title book();'
    }

    @Unroll
    void "two parameters of one operation, of one input type with different type arguments, are each checked: #order"() {
        when:
        build(TITLE_BOX + """@GraphQLOperation("mutation (\$a: BookInput!, \$b: BookInput!) { addBook(input: \$a) { title } other: addBook(input: \$b) { title } }")
            @GraphQLPath("addBook") Title both(TitleBox<$first> a, TitleBox<$second> b);""")

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The input field BookInput.title has the type String in the schema")
        e.message.contains("java.lang.Integer")

        where:
        order           | first     | second
        "String first"  | "String"  | "Integer"
        "Integer first" | "Integer" | "String"
    }

    void "a parameter of a generic input type is checked with its type argument"() {
        when:
        build(TITLE_BOX + '@GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { title } }") Title addInteger(TitleBox<Integer> input);')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The input field BookInput.title has the type String in the schema")
    }

    void "a parameter of a generic input type whose type argument fits the input field compiles"() {
        when:
        BeanDefinition<?> definition = build(TITLE_BOX + '@GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { title } }") Title addString(TitleBox<String> input);')

        then:
        prepared(definition, "addString")
    }

    void "a property whose type is an array of a type variable is checked as an array of the type argument: #input"() {
        when:
        BeanDefinition<?> definition = build('@io.micronaut.serde.annotation.Serdeable record Batch<T>(T[] values) {}\n'
                + "@GraphQLOperation(\"mutation (\$input: $input) { tagBooks($argument: \$input) { title } }\") java.util.List<Title> tag(Batch<String> input);")

        then:
        prepared(definition, "tag")

        where:
        input       | argument
        "TagsInput" | "tags"
    }

    void "a property whose type is a type variable bound to an array is checked as that array: #description"() {
        given:
        Files.writeString(clientDir.resolve("arrays.graphqls"), SCHEMA + '''
            input MatrixInput { values: [[String]] }
            extend type Mutation { fill(matrix: MatrixInput, tags: TagsInput): [Book!]! }
            ''')

        when:
        def definition = buildBeanDefinition('test.ArraysClient$Intercepted', """
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record Title(String title) {}

            @Serdeable
            record Box<T>(T values) {}

            @Serdeable
            record Batch<T>(T[] values) {}

            @GraphQLClient(value = "https://example.com", schema = "arrays.graphqls")
            interface ArraysClient {
                @GraphQLOperation("mutation (\$input: $input) { fill($argument: \$input) { title } }")
                java.util.List<Title> fill($parameter input);
            }
            """)

        then:
        prepared(definition, "fill")

        where:
        description                     | parameter         | input         | argument
        "a variable bound to String[]"  | "Box<String[]>"   | "TagsInput"   | "tags"
        "an array of String[]"          | "Batch<String[]>" | "MatrixInput" | "matrix"
    }

    void "a recursive input type whose properties wrap its type argument is checked without exhausting the compiler"() {
        given:
        Files.writeString(clientDir.resolve("tree.graphqls"), SCHEMA + '''
            input TreeInput { value: String children: [TreeInput] }
            extend type Mutation { plant(tree: TreeInput): [Book!]! }
            ''')

        when:
        def definition = buildBeanDefinition('test.TreeClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record Title(String title) {}

            @Serdeable
            record Tree<T>(String value, java.util.List<Tree<java.util.List<T>>> children) {}

            @GraphQLClient(value = "https://example.com", schema = "tree.graphqls")
            interface TreeClient {
                @GraphQLOperation("mutation ($tree: TreeInput) { plant(tree: $tree) { title } }")
                java.util.List<Title> plant(Tree<String> tree);
            }
            ''')

        then:
        prepared(definition, "plant")
    }

    void "a recursive input type whose type arguments unwrap at every level is checked to its last level"() {
        given:
        Files.writeString(clientDir.resolve("link.graphqls"), SCHEMA + '''
            input LinkInput { next: LinkInput }
            extend type Mutation { chain(link: LinkInput): [Book!]! }
            ''')

        when:
        buildBeanDefinition('test.LinkClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record Title(String title) {}

            @Serdeable
            record Link<T>(T next) {}

            @GraphQLClient(value = "https://example.com", schema = "link.graphqls")
            interface LinkClient {
                @GraphQLOperation("mutation ($link: LinkInput) { chain(link: $link) { title } }")
                java.util.List<Title> chain(Link<Link<Link<Integer>>> link);
            }
            ''')

        then: "the third link sends a number for the input object of its next field"
        def e = thrown(RuntimeException)
        e.message.contains("LinkInput")
        e.message.contains("Integer")
    }

    void "a recursive input type that passes a grown type argument on to another is checked where it reaches the first"() {
        given:
        Files.writeString(clientDir.resolve("rotate.graphqls"), SCHEMA + '''
            input LinkInput { value: String, next: LinkInput }
            extend type Mutation { rotate(link: LinkInput): [Book!]! }
            ''')

        when:
        buildBeanDefinition('test.RotateClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record Title(String title) {}

            @Serdeable
            record Link<A, B, C>(A value, Link<B, C, java.util.List<String>> next) {}

            @GraphQLClient(value = "https://example.com", schema = "rotate.graphqls")
            interface RotateClient {
                @GraphQLOperation("mutation ($link: LinkInput) { rotate(link: $link) { title } }")
                java.util.List<Title> rotate(Link<String, String, String> link);
            }
            ''')

        then: "the fourth link sends a list for the string of its value field"
        def e = thrown(RuntimeException)
        e.message.contains("LinkInput.value")
    }

    void "a recursive input type that wraps its type argument in a list is checked past the dimensions of the schema's lists"() {
        given:
        Files.writeString(clientDir.resolve("nest.graphqls"), SCHEMA + '''
            input LinkInput { value: [[String]], next: LinkInput }
            extend type Mutation { nest(link: LinkInput): [Book!]! }
            ''')

        when:
        buildBeanDefinition('test.NestClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record Title(String title) {}

            @Serdeable
            record Link<T>(T value, Link<java.util.List<T>> next) {}

            @GraphQLClient(value = "https://example.com", schema = "nest.graphqls")
            interface NestClient {
                @GraphQLOperation("mutation ($link: LinkInput) { nest(link: $link) { title } }")
                java.util.List<Title> nest(Link<Object> link);
            }
            ''')

        then: "the fourth link sends a list of three dimensions for the list of two of its value field"
        def e = thrown(RuntimeException)
        e.message.contains("The input field LinkInput.value element element is not a list in the schema")
    }

    void "a recursive input type is checked past the dimensions of the lists of the input types it holds"() {
        given:
        Files.writeString(clientDir.resolve("boxes.graphqls"), SCHEMA + '''
            input BoxInput { value: [[String]] }
            input BoxLinkInput { box: BoxInput, next: BoxLinkInput }
            extend type Mutation { boxes(link: BoxLinkInput): [Book!]! }
            ''')

        when:
        buildBeanDefinition('test.BoxClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record Title(String title) {}

            @Serdeable
            record Box<T>(T value) {}

            @Serdeable
            record BoxLink<T>(Box<T> box, BoxLink<java.util.List<T>> next) {}

            @GraphQLClient(value = "https://example.com", schema = "boxes.graphqls")
            interface BoxClient {
                @GraphQLOperation("mutation ($link: BoxLinkInput) { boxes(link: $link) { title } }")
                java.util.List<Title> boxes(BoxLink<Object> link);
            }
            ''')

        then: "the box of the fourth link sends a list of three dimensions for the list of two of its value field"
        def e = thrown(RuntimeException)
        e.message.contains("The input field BoxInput.value element element is not a list in the schema")
    }

    @Timeout(30)
    void "an input type that several fields share is counted once, so a chain of shared input types is checked in linear time, though each refers back to the first"() {
        given: "40 input types, each held by two fields of the one before it and referring back to the first, which a rescan of each would visit 2^40 times"
        String chain = (0..<40).collect { "input Level${it}Input { left: Level${it + 1}Input, right: Level${it + 1}Input, back: Level0Input }" }.join("\n")
        Files.writeString(clientDir.resolve("shared.graphqls"), SCHEMA + chain + '''
            input Level40Input { values: [[String]] }
            input HoldInput { title: String, chain: Level0Input }
            extend type Mutation { hold(input: HoldInput): [Book!]! }
            ''')

        when:
        buildBeanDefinition('test.HoldClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record Title(String title) {}

            @Serdeable
            record Hold(String title) {}

            @GraphQLClient(value = "https://example.com", schema = "shared.graphqls")
            interface HoldClient {
                @GraphQLOperation("mutation ($input: HoldInput) { hold(input: $input) { title } }")
                java.util.List<Title> hold(Hold input);
            }
            ''')

        then:
        noExceptionThrown()
    }

    void "a property whose type is an array of a type variable fails the build for a scalar input field"() {
        when:
        build('@io.micronaut.serde.annotation.Serdeable record Batch<T>(T[] values) {}\n'
                + '@GraphQLOperation("mutation ($input: LabelInput) { tagBooks(label: $input) { title } }") java.util.List<Title> label(Batch<String> input);')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("LabelInput.values")
    }

    @Unroll
    void "two parameters of one operation, of one generic input type with an array type argument and another, are each checked: #order"() {
        when:
        build('@io.micronaut.serde.annotation.Serdeable record Box<T>(T values) {}\n'
                + """@GraphQLOperation("mutation (\$a: LabelInput, \$b: LabelInput) { tagBooks(label: \$a) { title } other: tagBooks(label: \$b) { title } }")
            java.util.List<Title> both(Box<$first> a, Box<$second> b);""")

        then:
        def e = thrown(RuntimeException)
        e.message.contains("LabelInput.values")

        where:
        order            | first      | second
        "String first"   | "String"   | "String[]"
        "String[] first" | "String[]" | "String"
    }

    static final String INCLUDE = "@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include."

    private BeanDefinition<?> buildBookBy(String annotation, String components) {
        Files.writeString(clientDir.resolve("schema.graphqls"), SCHEMA + '''
            extend type Query { bookBy(by: BookBy!): Book }
            input BookBy @oneOf { id: ID isbn: String number: Int }
            ''')
        build("$annotation @io.micronaut.serde.annotation.Serdeable record BookBy($components) {}\n"
            + '@GraphQLOperation("query ($by: BookBy!) { bookBy(by: $by) { title } }") @Nullable Title bookBy(BookBy by);')
    }

    @Unroll
    void "a class of a @oneOf input that writes a null or several fields fails the build: #description"() {
        when:
        buildBookBy(annotation, components)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The property $property of test.LibraryClient\$BookBy is written even when")
        e.message.contains("the input type BookBy is a @oneOf type, which takes exactly one field, not null")

        where:
        description                          | annotation               | components                                                                    | property
        "no inclusion"                       | ""                       | "@Nullable String id, @Nullable String isbn"                                  | "id"
        "one that is not left out"           | ""                       | INCLUDE + "NON_NULL) @Nullable String id, @Nullable String isbn"              | "isbn"
        "a property that overrides the type" | INCLUDE + "NON_NULL)"    | INCLUDE + "ALWAYS) @Nullable String id, @Nullable String isbn"                | "id"
        "an empty Optional"                  | INCLUDE + "NON_NULL)"    | "java.util.Optional<String> id, @Nullable String isbn"                        | "id"
        "a primitive"                        | INCLUDE + "NON_NULL)"    | "@Nullable String id, int number"                                             | "number"
        "a single nullable property"         | ""                       | "@Nullable String id"                                                         | "id"
    }

    @Unroll
    void "a class of a @oneOf input that writes only the field that is set compiles: #description"() {
        expect:
        prepared(buildBookBy(annotation, components), "bookBy")

        where:
        description                   | annotation                 | components
        "the inclusion of the type"   | INCLUDE + "NON_NULL)"      | "@Nullable String id, @Nullable String isbn"
        "that of each property"       | ""                         | INCLUDE + "NON_NULL) @Nullable String id, " + INCLUDE + "NON_EMPTY) @Nullable String isbn"
        "an absent Optional"          | INCLUDE + "NON_ABSENT)"    | "java.util.Optional<String> id, java.util.OptionalInt number"
        "an omitted InputValue"       | ""                         | "io.micronaut.graphql.InputValue<String> id, io.micronaut.graphql.InputValue<Integer> number"
        "a single non-null property"  | ""                         | "String id"
    }

    static final String TITLE_BOX = '@io.micronaut.serde.annotation.Serdeable record TitleBox<T>(T title, Integer pages, Genre genre) {}\n'

    @Unroll
    void "#description fails the build"() {
        when:
        build(methods)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                       | methods                                                                                                         | message
        "a syntax error"                  | '@GraphQLOperation("{ books { title }") java.util.List<Title> books();'                                         | "The GraphQL document of LibraryClient.books is not valid"
        "a field missing from the schema" | '@GraphQLOperation("{ books { titel } }") java.util.List<Title> books();'                                       | "is not valid against the schema of the service: Field 'titel' in type 'Book' is undefined"
        "several operations"              | '@GraphQLOperation("query A { books { title } } query B { books { title } }") java.util.List<Title> books();'   | "has several operations, A, B. Name the one to run"
        "an unknown operation"            | '@GraphQLOperation(value = "query A { books { title } }", operationName = "C") java.util.List<Title> books();' | "has no operation C. Its operations are A"
        "no operation"                    | 'java.util.List<Title> books();'                                                                                | "runs a GraphQL operation, which @GraphQLOperation gives"
        "a parameter of no variable"      | METHODS.replace("Book book(String id)", "Book book(String isbn)")                                               | "The parameter isbn of LibraryClient.book binds the variable \$isbn, which the operation does not declare. Its variables are \$id"
        "an unbound required variable"    | METHODS.replace("Book book(String id)", "Book book()")                                                          | "The variable \$id of the operation of LibraryClient.book is required, but no parameter binds it"
        "a nullable non-null variable"    | METHODS.replace("Book book(String id)", "Book book(@Nullable String id)")                                       | "The variable \$id is non-null in the schema, but the parameter id of LibraryClient.book is declared nullable"
        "a variable of another type"      | METHODS.replace("ticks(int count)", "ticks(boolean count)")                                                     | "The variable \$count has the type Int in the schema, but the parameter count of LibraryClient.ticks is boolean, which the client writes as a JSON boolean. An Int takes an integral number within 32 bits"
        "a list variable"                 | METHODS.replace("ticks(int count)", "ticks(java.util.List<Integer> count)")                                     | "The variable \$count is not a list in the schema, but the parameter count of LibraryClient.ticks is a collection"
        "an unselected property"          | METHODS.replace("{ id title pages genre author { name } }", "{ id title genre author { name } }")               | "The property pages of test.Book is not selected: the operation of LibraryClient.book selects no field pages of Book, only id, title, genre, author"
        "a primitive nullable field"      | METHODS + '@GraphQLOperation("{ books { pages } }") java.util.List<Pages> pages();'                             | "The field Book.pages is nullable in the schema, but the property pages of Pages is the primitive type int"
        "a list mismatch"                 | METHODS.replace("java.util.List<Title> books()", "Title books()")                                               | "The field Query.books is a list in the schema, but the return type of LibraryClient.books is test.Title, which is not a collection"
        "an enum without a value"         | METHODS + '@GraphQLOperation("{ books { genre } }") java.util.List<Fiction> genres();'                          | "The field Book.genre is the enum Genre, whose value HISTORY test.Only has no constant for"
        "a scalar mismatch"               | METHODS + '@GraphQLOperation("{ books { pages } }") java.util.List<Flag> flags();'                              | "The field Book.pages has the type Int in the schema, but the property pages of Flag is java.lang.Boolean"
        "a type that is not serdeable"    | METHODS + '@GraphQLOperation("{ books { title } }") java.util.List<Plain> plain();'                             | "whose values the client reads into test.Plain with Micronaut Serialization, but it is not annotated with @Serdeable"
        "an input property not a field"   | METHODS.replace("Title addBook(BookInput input)", "Title addBook(ExtraInput input)")                            | "The property isbn of test.ExtraInput has no field in the input type BookInput, which the service rejects"
        "an input without a field"        | METHODS.replace("Title addBook(BookInput input)", "Title addBook(ShortInput input)")                            | "The input type BookInput has the required field genre, which test.ShortInput has no property for"
        "a path to no field"              | METHODS + '@GraphQLOperation("{ book(id: 1) { title } }") @GraphQLPath("book.author") Author author();'         | "The operation of LibraryClient.author selects no field author in book for the path of the value it returns. It selects title"
        "a path through a list"           | METHODS + '@GraphQLOperation("{ books { title } }") @GraphQLPath("books.title") String title();'                | "goes through the list books"
        "a subscription not a publisher"  | METHODS.replace("org.reactivestreams.Publisher<Integer> ticks", "Integer ticks")                                | "The operation of LibraryClient.ticks is a subscription, so the method returns a Publisher"
        "a missing document file"         | '@GraphQLOperation(documentName = "missing") java.util.List<Title> books();'                                    | "The GraphQL document missing does not exist: there is no missing.graphql or missing.gql in"
        "a bean for a scalar variable"    | METHODS + '@GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }") @Nullable Title find(Title id);'  | "The variable \$id has the type ID in the schema, but the parameter id of LibraryClient.find is test.Title, which the client writes as an object"
        "a map for a list field"          | METHODS + '@GraphQLOperation("{ books { title } }") java.util.Map<String, Object> bookMap();'                  | "The field Query.books is a list in the schema, but the return type of LibraryClient.bookMap is java.util.Map, which is not a collection"
        "a @JsonValue of an object"       | METHODS + '@GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }") @Nullable Title find(WrappedTitle id);' | "The variable \$id has the type ID in the schema, but the @JsonValue value of the parameter id of LibraryClient.find is test.Title, which the client writes as an object"
        "a @JsonValue list"               | METHODS + '@GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }") @Nullable Title find(Ids id);'   | "The variable \$id is not a list in the schema, but the @JsonValue ids of the parameter id of LibraryClient.find is a collection, java.util.List"
        "an int for a String variable"    | METHODS + '@GraphQLOperation("query ($title: String) { search(title: $title) { title } }") java.util.List<Title> byTitle(int title);' | "The variable \$title has the type String in the schema, but the parameter title of LibraryClient.byTitle is int, which the client writes as an integral JSON number within 32 bits. A String takes a JSON string"
        "a long for an Int variable"      | METHODS + '@GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }") org.reactivestreams.Publisher<Integer> longTicks(long count);' | "The variable \$count has the type Int in the schema, but the parameter count of LibraryClient.longTicks is long, which the client writes as an integral JSON number, which may not fit in 32 bits. An Int takes an integral number within 32 bits"
        "an empty OptionalInt"            | METHODS.replace("ticks(int count)", "ticks(java.util.OptionalInt count)")                                    | "The variable \$count is non-null in the schema, but the parameter count of LibraryClient.ticks is declared nullable"
        "an InputValue"                   | METHODS.replace("ticks(int count)", "ticks(io.micronaut.graphql.InputValue<Integer> count)")                 | "The variable \$count is non-null in the schema, but the parameter count of LibraryClient.ticks is declared nullable"
        "an InputValue, defaulted"        | METHODS + '@GraphQLOperation("subscription ($count: Int! = 10) { ticks(count: $count) }") org.reactivestreams.Publisher<Integer> maybeTicks(io.micronaut.graphql.InputValue<Integer> count);' | "The variable \$count is non-null in the schema, but the parameter count of LibraryClient.maybeTicks is declared nullable"
        "an InputValue of another type"   | METHODS + '@GraphQLOperation("query ($title: String) { search(title: $title) { title } }") java.util.List<Title> byTitle(io.micronaut.graphql.InputValue<Integer> title);' | "The variable \$title has the type String in the schema, but the parameter title of LibraryClient.byTitle is java.lang.Integer, which the client writes as an integral JSON number within 32 bits. A String takes a JSON string"
        "an InputValue for a non-null field" | METHODS.replace("Title addBook(BookInput input)", "Title addBook(BookPatch input)")                          | "The input field BookInput.title is non-null in the schema, but the property title of BookPatch of LibraryClient.addBook is declared nullable"
        "an enum written as a number"     | METHODS + '@GraphQLOperation("query ($title: String!) { search(title: $title) { title } }") java.util.List<Title> byCode(Code title);' | "The variable \$title has the type String in the schema, but the @JsonValue code of the parameter title of LibraryClient.byCode is int, which the client writes as an integral JSON number within 32 bits. A String takes a JSON string"
        "OptionalInt elements for [String]" | METHODS + '@GraphQLOperation("query ($tags: [String]) { tagged(tags: $tags) { title } }") java.util.List<Title> byTags(java.util.List<java.util.OptionalInt> tags);' | "The variable \$tags element has the type String in the schema, but the parameter tags element of LibraryClient.byTags is int, which the client writes as an integral JSON number within 32 bits. A String takes a JSON string"
        "OptionalInt elements for [Int!]" | METHODS + '@GraphQLOperation("query ($required: [Int!]) { tagged(required: $required) { title } }") java.util.List<Title> byRequired(java.util.List<java.util.OptionalInt> required);' | "The variable \$required element is non-null in the schema, but the parameter required element of LibraryClient.byRequired is declared nullable"
        "an OptionalInt array for an Int" | METHODS + '@GraphQLOperation("query ($first: Int) { search(first: $first) { title } }") java.util.List<Title> firstArray(java.util.OptionalInt[] first);' | "The variable \$first is not a list in the schema, but the parameter first of LibraryClient.firstArray is a collection"
        "an Object array for an Int"      | METHODS + '@GraphQLOperation("query ($first: Int) { search(first: $first) { title } }") java.util.List<Title> firstObjects(Object[] first);' | "The variable \$first is not a list in the schema, but the parameter first of LibraryClient.firstObjects is a collection"
        "a Map array for an object field" | METHODS + '@GraphQLOperation("{ book(id: 1) { title } }") java.util.Map<String, Object>[] mapArray();' | "The field Query.book is not a list in the schema, but"
        "a double for an ID variable"     | METHODS + '@GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }") @Nullable Title find(double id);' | "The variable \$id has the type ID in the schema, but the parameter id of LibraryClient.find is double, which the client writes as a JSON number, which may not be integral. An ID takes a JSON string or an integral number"
        "a nullable @JsonValue, defaulted" | METHODS + '@GraphQLOperation("subscription ($count: Int! = 10) { ticks(count: $count) }") org.reactivestreams.Publisher<Integer> maybeTicks(MaybeCount count);' | "The variable \$count is non-null in the schema, but the @JsonValue value of the parameter count of LibraryClient.maybeTicks is declared nullable"
        "a nullable @JsonValue"           | METHODS.replace("ticks(int count)", "ticks(MaybeCount count)")                                                | "The variable \$count is non-null in the schema, but the @JsonValue value of the parameter count of LibraryClient.ticks is declared nullable"
        "a @JsonValue of another scalar"  | METHODS.replace("ticks(int count)", "ticks(Label count)")                                                     | "The variable \$count has the type Int in the schema, but the @JsonValue label of the parameter count of LibraryClient.ticks is java.lang.String, which the client writes as a JSON string. An Int takes an integral number within 32 bits"
        "an int for a Float field"        | METHODS + '@GraphQLOperation("{ books { rating } }") java.util.List<IntRating> ratings();'                     | "The field Book.rating has the type Float in the schema, but the property rating of IntRating is java.lang.Integer, which cannot hold a Float with a fraction. Use double, Double or BigDecimal"
        "an Integer for an ID field"      | METHODS + '@GraphQLOperation("{ books { id } }") java.util.List<IntId> ids();'                                  | "The field Book.id has the type ID in the schema, but the property id of IntId is java.lang.Integer, which cannot hold every ID: the service writes an ID as a string, which may be any text, or an integer beyond 32 bits. Use String"
        "a short for an Int field"        | METHODS + '@GraphQLOperation("{ books { year } }") java.util.List<ShortYear> years();'                          | "The field Book.year has the type Int in the schema, but the property year of ShortYear is short, which cannot hold every Int, a 32-bit integer. Use int or Integer"
        "a String for an object field"    | METHODS + '@GraphQLOperation("{ books { author { name } } }") java.util.List<StringAuthor> authors();'          | "The field Book.author is the type Author in the schema, but the property author of StringAuthor is java.lang.String, which is not a class with properties"
        "a long for a Float root field"   | METHODS + '@GraphQLOperation("{ book(id: 1) { rating } }") @GraphQLPath("book.rating") @Nullable Long rating();' | "The field Book.rating has the type Float in the schema, but the return type of LibraryClient.rating is java.lang.Long, which cannot hold a Float with a fraction"
        "Short elements of an Int list"   | METHODS.replace("org.reactivestreams.Publisher<Integer> ticks", "org.reactivestreams.Publisher<Short> ticks")   | "The field Subscription.ticks has the type Int in the schema, but the return type of LibraryClient.ticks is java.lang.Short, which cannot hold every Int"
        "fields under two variables"      | METHODS + '@GraphQLOperation("query ($a: Boolean!, $b: Boolean!) { book(id: 1) { year @include(if: $a) year @skip(if: $b) } }") @GraphQLPath("book") @Nullable Year year(boolean a, boolean b);' | "The field Book.year may be left out of the response, as it is selected under @skip, @include, or @defer, or in a fragment on another type, but the property year of Year is the primitive type int"
        "a field only under @include"     | METHODS + '@GraphQLOperation("query ($all: Boolean!) { book(id: 1) { title } book(id: 1) @include(if: $all) { year } }") @GraphQLPath("book") @Nullable Year year(boolean all);' | "The field Book.year may be left out of the response, as it is selected under @skip, @include, or @defer, or in a fragment on another type, but the property year of Year is the primitive type int"
    }

    void "a type that holds only some values of an output scalar is warned of, and one that holds them all is not"() {
        when:
        build(METHODS + '''
            @GraphQLOperation("{ books { rating } }")
            java.util.List<FloatRating> floatRatings();

            @GraphQLOperation("{ books { rating } }")
            java.util.List<DoubleRating> doubleRatings();

            @GraphQLOperation("{ books { id } }")
            java.util.List<LongId> longIds();

            @GraphQLOperation("{ books { title } }")
            java.util.List<NumberTitle> numberTitles();

            @GraphQLOperation("{ books { year } }")
            java.util.List<Year> years();

            @GraphQLOperation("{ books { year } }")
            java.util.List<DoubleYear> doubleYears();

            @GraphQLOperation("{ books { year } }")
            java.util.List<BoxedDoubleYear> boxedDoubleYears();

            @GraphQLOperation("{ books { year } }")
            java.util.List<FloatYear> floatYears();

            @GraphQLOperation("{ book(id: 1) { year } }")
            @GraphQLPath("book.year")
            @Nullable Double yearAsDouble();
            ''')

        then: "a double or a Double holds every Int, as the warning of a float advises"
        warnings() == [
            "The field Book.rating has the type Float in the schema, but the property rating of FloatRating is java.lang.Float, which rounds a Float, a double-precision number. Use double, Double or BigDecimal",
            "The field Book.id has the type ID in the schema, but the property id of LongId is long, which reads an ID only when it is an integer: the service writes an ID as a string, which may be any text. Use String",
            "The field Book.title has the type String in the schema, but the property title of NumberTitle is int, which reads a String only when it is a number. Use String",
            "The field Book.year has the type Int in the schema, but the property year of FloatYear is float, which holds integers exactly only up to 2^24, so a larger Int is rounded. Use int, long or double"
        ]
    }

    void "a client takes the classes that its JSON mapper reads and writes as a scalar, whatever a coercer makes of them"() {
        given: "a service whose scalars are its own, such as a DateTime in milliseconds"
        Files.writeString(clientDir.resolve("hosts.graphqls"), """
            scalar DateTime
            type Query { host(address: String, zone: ID, at: DateTime): Host }
            type Host { id: ID! address: String! zone: String! seenAt: DateTime! startedAt: String! }
            """)

        when:
        def definition = buildBeanDefinition('test.HostClient$Intercepted', '''
            package test;

            import com.fasterxml.jackson.annotation.JsonCreator;
            import com.fasterxml.jackson.annotation.JsonValue;
            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;
            import org.jspecify.annotations.Nullable;
            import java.net.InetAddress;
            import java.util.Date;
            import java.util.TimeZone;

            @Serdeable
            record HostId(@JsonValue String value) {
                @JsonCreator
                static HostId of(String value) {
                    return new HostId(value);
                }
            }

            @Serdeable
            record Host(HostId id, InetAddress address, TimeZone zone, long seenAt, Date startedAt) {}

            @GraphQLClient(value = "https://example.com", schema = "hosts.graphqls")
            interface HostClient {
                @GraphQLOperation("query ($address: String, $zone: ID, $at: DateTime) { host(address: $address, zone: $zone, at: $at) { id address zone seenAt startedAt } }")
                @Nullable Host host(InetAddress address, TimeZone zone, long at);
            }
            ''')

        then:
        prepared(definition, "host").stringValues(PreparedOperation, "variables") == ["address", "zone", "at"] as String[]
    }

    @Unroll
    void "an upload fails the build, as the client does not support it: #description"() {
        given:
        Files.writeString(clientDir.resolve("uploads.graphqls"), UPLOADS)

        when:
        buildBeanDefinition('test.UploadClient$Intercepted', uploadClient(method, schema))

        then:
        def e = thrown(RuntimeException)
        e.message.contains(what + " takes an Upload, but a @GraphQLClient does not support uploads: it sends its requests as JSON."
            + " Send the file in a multipart request with an HTTP client")

        where:
        description                  | schema             | what                                        | method
        "bytes"                      | "uploads.graphqls" | 'The variable $file'                        | 'mutation ($file: Upload!) { send(file: $file) }") String send(byte[] file);'
        "a file"                     | "uploads.graphqls" | 'The variable $file'                        | 'mutation ($file: Upload!) { send(file: $file) }") String send(java.io.File file);'
        "an object"                  | "uploads.graphqls" | 'The variable $file'                        | 'mutation ($file: Upload!) { send(file: $file) }") String send(Object file);'
        "a list"                     | "uploads.graphqls" | 'The variable $files'                       | 'mutation ($files: [Upload!]) { sendAll(files: $files) }") String send(java.util.List<Object> files);'
        "a list as an object"        | "uploads.graphqls" | 'The variable $files'                       | 'mutation ($files: [Upload!]) { sendAll(files: $files) }") String send(Object files);'
        "a field of an input object" | "uploads.graphqls" | 'The input field AttachmentInput.file'      | 'mutation ($input: AttachmentInput) { attach(input: $input) }") String send(Attachment input);'
        "one in a nested object"     | "uploads.graphqls" | 'The input field AttachmentInput.file'      | 'mutation ($input: MessageInput) { post(input: $input) }") String send(Message input);'
        "one without a schema"       | ""                 | 'The variable $file'                        | 'mutation ($file: Upload!) { send(file: $file) }") String send(byte[] file);'
        "a list without a schema"    | ""                 | 'The variable $files'                       | 'mutation ($files: [Upload!]!) { sendAll(files: $files) }") String send(Object files);'
    }

    void "an optional upload that a client does not give compiles"() {
        given:
        Files.writeString(clientDir.resolve("uploads.graphqls"), UPLOADS)

        when:
        def definition = buildBeanDefinition('test.UploadClient$Intercepted',
            uploadClient('mutation ($input: AttachmentInput, $file: Upload) { attach(input: $input) sendAll(files: [$file]) }")'
                + ' @GraphQLPath("attach") String send(Named input);', "uploads.graphqls"))

        then:
        prepared(definition, "send").stringValues(PreparedOperation, "variables") == ["input"] as String[]
    }

    static final String UPLOADS = """
        scalar Upload
        type Query { a: String }
        type Mutation {
            send(file: Upload!): String!
            sendAll(files: [Upload]): String!
            attach(input: AttachmentInput): String!
            post(input: MessageInput): String!
        }
        input AttachmentInput { name: String! file: Upload }
        input MessageInput { attachments: [AttachmentInput!]! }
        """

    static String uploadClient(String method, String schema) {
        """
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record Attachment(String name, Object file) {}

            @Serdeable
            record Named(String name) {}

            @Serdeable
            record Message(java.util.List<Attachment> attachments) {}

            @GraphQLClient(value = "https://example.com", schema = "$schema")
            interface UploadClient {
                @GraphQLOperation("$method
            }
            """
    }

    void "a byte[] is a custom scalar, which the client writes as Base64"() {
        given:
        Files.writeString(clientDir.resolve("files.graphqls"), FILES)

        when:
        def definition = buildBeanDefinition('test.FileClient$Intercepted', fileClient(
            'mutation ($content: Base64!, $parts: [Base64!], $input: FileInput) { write(content: $content, parts: $parts, input: $input) { content parts } }',
            'FileData write(byte[] content, java.util.List<byte[]> parts, FileData input);'))

        then:
        prepared(definition, "write").stringValues(PreparedOperation, "variables") == ["content", "parts", "input"] as String[]
    }

    @Unroll
    void "a byte[] for #description fails the build"() {
        given:
        Files.writeString(clientDir.resolve("files.graphqls"), FILES)

        when:
        buildBeanDefinition('test.FileClient$Intercepted', fileClient(document, method))

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description           | document                                                                        | method                          | message
        "a String"            | 'mutation ($name: String) { rename(name: $name) }'                              | 'String write(byte[] name);'    | 'The variable $name is not a list in the schema, but the parameter name of FileClient.write is a collection, byte[]'
        "a list of integers"  | 'mutation ($bytes: [Int!]) { writeBytes(bytes: $bytes) }'                       | 'String write(byte[] bytes);'   | 'The variable $bytes is a list in the schema, but the parameter bytes of FileClient.write is a byte[], which the client writes as one Base64 text. Use a List of its elements'
        "a list of the scalar" | 'mutation ($parts: [Base64!]) { writeAll(parts: $parts) }'                     | 'String write(byte[] parts);'   | 'The variable $parts is a list in the schema, but the parameter parts of FileClient.write is a byte[], which the client writes as one Base64 text. Use a List of its elements'
    }

    static final String FILES = """
        scalar Base64
        type Query { a: String }
        type Mutation {
            write(content: Base64!, parts: [Base64!], input: FileInput): File!
            rename(name: String): String!
            writeBytes(bytes: [Int!]): String!
            writeAll(parts: [Base64!]): String!
        }
        type File { content: Base64! parts: [Base64!]! }
        input FileInput { content: Base64! parts: [Base64!]! }
        """

    static String fileClient(String document, String method) {
        """
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record FileData(byte[] content, java.util.List<byte[]> parts) {}

            @GraphQLClient(value = "https://example.com", schema = "files.graphqls")
            interface FileClient {
                @GraphQLOperation("$document")
                $method
            }
            """
    }

    void "a collection is a custom scalar whose JSON may be an array, and an Iterable class one of any JSON"() {
        given:
        Files.writeString(clientDir.resolve("places.graphqls"), """
            scalar Position
            scalar Shape
            type Query { place(at: Position!, within: Shape, near: PlaceInput): Place }
            type Place { at: Position! corners: [Position!]! shape: Shape! }
            input PlaceInput { at: Position! }
            """)

        when:
        def definition = buildBeanDefinition('test.PlaceClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;
            import org.jspecify.annotations.Nullable;
            import java.util.Iterator;
            import java.util.List;

            @Serdeable
            record Shape(double width, double height) implements Iterable<Double> {
                @Override
                public Iterator<Double> iterator() {
                    return List.of(width, height).iterator();
                }
            }

            @Serdeable
            record Place(List<Double> at, List<double[]> corners, Shape shape) {}

            @Serdeable
            record PlaceInput(double[] at) {}

            @GraphQLClient(value = "https://example.com", schema = "places.graphqls")
            interface PlaceClient {
                @GraphQLOperation("query ($at: Position!, $within: Shape, $near: PlaceInput) { place(at: $at, within: $within, near: $near) { at corners shape } }")
                @Nullable Place place(List<Double> at, Shape within, PlaceInput near);
            }
            ''')

        then:
        prepared(definition, "place").stringValues(PreparedOperation, "variables") == ["at", "within", "near"] as String[]
    }

    void "the names that the naming strategy of a class makes are checked against the schema: #annotations"() {
        when:
        buildNaming(annotations, 'String firstName, @com.fasterxml.jackson.annotation.JsonProperty("nick") @Nullable String alias', "first_name", true)
        buildNaming(annotations, 'String firstName, @com.fasterxml.jackson.annotation.JsonProperty("nick") @Nullable String alias', "first_name", false)

        then:
        warningsOfNames().empty

        when: "the service has the name of the property"
        buildNaming(annotations, 'String firstName', "firstName", true)

        then: "the client writes another one"
        def e = thrown(RuntimeException)
        e.message.contains("The property firstName of test.Person, whose JSON name is first_name, has no field in the input type PersonInput," +
                " which the service rejects. Its fields are firstName, nick")

        when:
        buildNaming(annotations, 'String firstName', "firstName", false)

        then: "and reads another one"
        e = thrown(RuntimeException)
        e.message.contains("The property firstName of test.Person is not selected: the operation of NamingClient.person" +
                " selects no field first_name of Person, only firstName, nick")

        where:
        annotations << [
            "@Serdeable(naming = SnakeCaseStrategy.class)",
            "@Serdeable.Serializable(naming = SnakeCaseStrategy.class) @Serdeable.Deserializable(naming = SnakeCaseStrategy.class)"
        ]
    }

    void "a required input field that the naming strategy of a class names is found, and another one is missed"() {
        when:
        buildNaming("@Serdeable(naming = SnakeCaseStrategy.class)", 'String nick', "first_name", true)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The input type PersonInput has the required field first_name, which test.Person has no property for")
    }

    void "a naming strategy that is not known when the application compiles is warned of, and checks no names: #annotations, input #input"() {
        when:
        buildNaming(annotations, 'String firstName, @Nullable String nick', "x_firstName", input)

        then:
        warningsOfNames() == warned

        where:
        annotations                                                                                                          | input || warned
        "@Serdeable(naming = Prefixed.class)"                                                                                | true  || [UNKNOWN_INPUT]
        "@Serdeable(naming = Prefixed.class)"                                                                                | false || [UNKNOWN_RESULT]
        "@Serdeable.Serializable(naming = SnakeCaseStrategy.class) @Serdeable.Deserializable(naming = IdentityStrategy.class)" | true  || [UNKNOWN_INPUT]
        "@Serdeable.Serializable @Serdeable.Deserializable(naming = SnakeCaseStrategy.class)"                                | true  || [UNKNOWN_INPUT]
        "@Serdeable.Serializable(naming = SnakeCaseStrategy.class) @Serdeable.Deserializable"                                | false || [UNKNOWN_RESULT]
        "@Serdeable @tools.jackson.databind.annotation.JsonNaming(tools.jackson.databind.PropertyNamingStrategies.SnakeCaseStrategy.class)" | true  || [UNKNOWN_INPUT]
    }

    void "a property that @JsonProperty names is checked, though the naming strategy of its class is not known"() {
        when:
        buildNaming("@Serdeable(naming = Prefixed.class)", 'String firstName, @com.fasterxml.jackson.annotation.JsonProperty("nik") String nick',
                "x_firstName", input)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        input || message
        true  || "The property nick of test.Person, whose JSON name is nik, has no field in the input type PersonInput"
        false || "The property nick of test.Person is not selected: the operation of NamingClient.person selects no field nik of Person"
    }

    void "the naming strategies of Micronaut Serialization name a property as it does: #strategy"() {
        given:
        def names = ["firstName", "FirstName", "first", "aName", "urlOfAPI", "URL", "line2", "address2Line", "first_name", "x"]

        expect:
        names.collect { JsonNames.strategy(strategy).apply(it) } ==
                names.collect { name -> PropertyNamingStrategy.forName(strategy).get().translate(new AnnotatedElement() {
                    @Override
                    String getName() {
                        name
                    }
                }) }

        where:
        strategy << PropertyNamingStrategy.fields.collect { it.get(null).class.name }
    }

    void "a naming strategy of an application is not known"() {
        expect:
        JsonNames.strategy("example.SnakeCaseStrategy") == null
        JsonNames.strategy("io.micronaut.serde.config.naming.OtherStrategy") == null
    }

    static final String UNKNOWN_INPUT = "The properties of test.Person are not checked against the fields of the input type PersonInput: their" +
            " JSON names depend on a naming strategy that is not known when the application compiles. Those that @JsonProperty names are checked"
    static final String UNKNOWN_RESULT = "The properties of test.Person are not checked against the selected fields of Person: their" +
            " JSON names depend on a naming strategy that is not known when the application compiles. Those that @JsonProperty names are checked"

    private List<String> warningsOfNames() {
        lastParser.diagnosticCollector.diagnostics
                .findAll { it.kind == Diagnostic.Kind.WARNING && it.getMessage(Locale.ROOT).contains("naming strategy") }
                .collect { it.getMessage(Locale.ROOT) }
    }

    /**
     * Compiles a client that writes, or reads, a person.
     */
    private BeanDefinition<?> buildNaming(String annotations, String properties, String field, boolean input) {
        Files.writeString(clientDir.resolve("naming.graphqls"), """
            type Query { person: Person add(person: PersonInput!): Boolean }
            type Person { $field: String! nick: String }
            input PersonInput { $field: String! nick: String }
            """)
        buildBeanDefinition('test.NamingClient$Intercepted', """
            package test;

            import io.micronaut.core.annotation.AnnotatedElement;
            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;
            import io.micronaut.serde.config.naming.*;
            import org.jspecify.annotations.Nullable;

            $annotations
            record Person($properties) {}

            class Prefixed implements PropertyNamingStrategy {
                @Override
                public String translate(AnnotatedElement element) {
                    return "x_" + element.getName();
                }
            }

            @GraphQLClient(value = "https://example.com", schema = "naming.graphqls")
            interface NamingClient {
            """ + (input ? """
                @GraphQLOperation("query (\$person: PersonInput!) { add(person: \$person) }")
                @Nullable Boolean add(Person person);
                """ : """
                @GraphQLOperation("{ person { $field nick } }")
                @Nullable Person person();
                """) + '}')
    }

    void "a missing schema fails the build"() {
        when:
        build(METHODS, 'schema = "other.graphqls"')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The GraphQL client LibraryClient is validated against the schema of its service")
        e.message.contains("other.graphqls, which does not exist")
    }

    void "a client without a URL fails the build"() {
        when:
        buildBeanDefinition('test.LibraryClient$Intercepted', TYPES + '''
            @io.micronaut.graphql.client.annotation.GraphQLClient
            interface LibraryClient {
                @io.micronaut.graphql.client.annotation.GraphQLOperation("{ books { title } }")
                java.util.List<Title> books();
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("A @GraphQLClient needs the URL of the service, or its service id")
    }

    private List<String> warnings() {
        lastParser.diagnosticCollector.diagnostics
                .findAll { it.kind == Diagnostic.Kind.WARNING && it.getMessage(Locale.ROOT).contains(" in the schema, but ") }
                .collect { it.getMessage(Locale.ROOT) }
    }

    @Override
    protected JavaParser newJavaParser() {
        lastParser = new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> options = new LinkedHashSet<>(super.getCompilerOptions())
                if (clientDirOption) {
                    options << "-A" + GraphQLClientVisitor.CLIENT_DIR_OPTION + "=" + clientDir
                }
                return options
            }
        }
        return lastParser
    }

    private static ExecutableMethod<?, ?> prepared(BeanDefinition<?> definition, String name) {
        ExecutableMethod<?, ?> method = definition.executableMethods.find { it.methodName == name }
        assert method != null && method.hasAnnotation(PreparedOperation)
        return method
    }

    private BeanDefinition<?> build(String methods, String members = "") {
        buildBeanDefinition('test.LibraryClient$Intercepted', TYPES + '''
            @Serdeable
            record Pages(int pages) {}

            enum Only { FICTION }

            @Serdeable
            record Fiction(Only genre) {}

            @Serdeable
            record Flag(Boolean pages) {}

            record Plain(String title) {}

            @Serdeable
            record ExtraInput(String title, Integer pages, Genre genre, String isbn) {}

            @Serdeable
            record ShortInput(String title) {}

            @Serdeable
            record Year(int year) {}

            @Serdeable
            record IntRating(@Nullable Integer rating) {}

            @Serdeable
            record FloatRating(@Nullable Float rating) {}

            @Serdeable
            record DoubleRating(@Nullable Double rating) {}

            @Serdeable
            record IntId(Integer id) {}

            @Serdeable
            record LongId(long id) {}

            @Serdeable
            record ShortYear(short year) {}

            @Serdeable
            record DoubleYear(double year) {}

            @Serdeable
            record BoxedDoubleYear(Double year) {}

            @Serdeable
            record FloatYear(float year) {}

            @Serdeable
            record NumberTitle(int title) {}

            @Serdeable
            record StringAuthor(String author) {}

            @Serdeable
            record Count(int value) {
                @com.fasterxml.jackson.annotation.JsonValue
                public int value() { return value; }
            }

            enum Code {
                LOW, HIGH;

                @com.fasterxml.jackson.annotation.JsonValue
                public int code() { return ordinal() + 1; }
            }

            @Serdeable
            record Label(String label) {
                @com.fasterxml.jackson.annotation.JsonValue
                public String label() { return label; }
            }

            @Serdeable
            record Ids(java.util.List<String> ids) {
                @com.fasterxml.jackson.annotation.JsonValue
                public java.util.List<String> ids() { return ids; }
            }

            @Serdeable
            record MaybeCount(@Nullable Integer value) {
                @com.fasterxml.jackson.annotation.JsonValue
                public @Nullable Integer value() { return value; }
            }

            @Serdeable
            record RequiredName(@org.jspecify.annotations.NonNull String name) {}

            @Serdeable
            record WithAuthor(RequiredName author) {}

            @Serdeable
            record LibraryView(WithAuthor book) {}

            @Serdeable
            record WrappedTitle(Title value) {
                @com.fasterxml.jackson.annotation.JsonValue
                public Title value() { return value; }
            }

            @Serdeable
            record TypeRef(@Nullable String name) {}

            @Serdeable
            record SchemaInfo(TypeRef queryType) {}

            @Serdeable
            record OptionalInput(String title, java.util.Optional<Integer> pages, Genre genre) {}

            @Serdeable
            record BookPatch(io.micronaut.graphql.InputValue<String> title, io.micronaut.graphql.InputValue<Integer> pages, Genre genre) {}

            @Serdeable
            record TagsPatch(io.micronaut.graphql.InputValue<java.util.List<String>> values) {}

            @Serdeable
            record LabelPatch(io.micronaut.graphql.InputValue<String> values) {}

            @io.micronaut.graphql.client.annotation.GraphQLClient(value = "https://example.com"''' + (members ? ", " + members : "") + ''')
            interface LibraryClient {
            ''' + methods.replace('@GraphQLOperation', '@io.micronaut.graphql.client.annotation.GraphQLOperation')
                .replace('@GraphQLPath', '@io.micronaut.graphql.client.annotation.GraphQLPath')
                .replace('@GraphQLVariable', '@io.micronaut.graphql.client.annotation.GraphQLVariable')
                .replace('GraphQLResponse<', 'io.micronaut.graphql.client.GraphQLResponse<') + '''
            }
            ''')
    }

    void "@SerdeImport allows unannotated external DTOs on client operations"() {
        when:
        def beanDef = buildBeanDefinition('test.ImportedClient$Intercepted', '''
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.SerdeImport;

            @Introspected
            record ImportedTitle(String title) {}

            @SerdeImport(ImportedTitle.class)
            @GraphQLClient("https://example.com")
            interface ImportedClient {
                @GraphQLOperation("{ books { title } }")
                java.util.List<ImportedTitle> books();
            }
            ''')

        then:
        beanDef != null
    }

    @Unroll
    void "@SerdeImport on a configuration class imports a client's DTO, whatever the order of the classes: #order"() {
        given:
        String config = """
            @SerdeImport(ExternalTitle.class)
            class SerdeConfig {}
            """
        String client = """
            @GraphQLClient("https://example.com")
            interface OrderedClient {
                @GraphQLOperation("{ books { title } }")
                java.util.List<ExternalTitle> books();
            }
            """

        when:
        def beanDef = buildBeanDefinition('test.OrderedClient$Intercepted', """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.SerdeImport;

            @Introspected
            record ExternalTitle(String title) {}
            ${configFirst ? config + client : client + config}
            """)

        then:
        beanDef != null

        where:
        order                     | configFirst
        "the import first"        | true
        "the client first"        | false
    }

    void "a DTO that no @SerdeImport imports fails once every class has been visited"() {
        when:
        buildBeanDefinition('test.UnimportedClient$Intercepted', """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.SerdeImport;

            @Introspected
            record External(String title) {}

            @Introspected
            record Other(String title) {}

            @GraphQLClient("https://example.com")
            interface UnimportedClient {
                @GraphQLOperation("{ books { title } }")
                java.util.List<External> books();
            }

            @SerdeImport(Other.class)
            class SerdeConfig {}
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("whose values the client reads into test.External with Micronaut Serialization, but it is not annotated with @Serdeable")
    }

    void "@Header parameters skip GraphQL variable binding and static headers are recorded"() {
        when:
        def beanDef = buildBeanDefinition('test.HeaderClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.http.annotation.Header;
            import io.micronaut.serde.annotation.Serdeable;

            @Serdeable
            record Title(String title) {}

            @Header(name = "X-Client", value = "one")
            @GraphQLClient("https://example.com")
            interface HeaderClient {
                @Header(name = "X-Method", value = "two")
                @GraphQLOperation(value = "{ books { title } }", useGet = true)
                java.util.List<Title> books(@Header("X-Tenant") String tenant);
            }
            ''')
        ExecutableMethod method = beanDef.getRequiredMethod("books", String)
        def prepared = method.getAnnotation(PreparedOperation)

        then:
        prepared.stringValues("variables") as List == [""]
        prepared.stringValues("headerParameters") as List == ["X-Tenant"]
        prepared.booleanValue("useGet").orElse(false)
        prepared.stringValues("headers") as List == ["X-Client\u0000one", "X-Method\u0000two"]
    }

    void "a parameter cannot be both a @Header and a @GraphQLVariable"() {
        when:
        buildBeanDefinition('test.HeaderVariableClient', TYPES + '''
            @io.micronaut.graphql.client.annotation.GraphQLClient("https://example.com")
            interface HeaderVariableClient {
                @io.micronaut.graphql.client.annotation.GraphQLOperation("{ books { title } }")
                java.util.List<Title> books(@io.micronaut.http.annotation.Header("X-Tenant") @io.micronaut.graphql.client.annotation.GraphQLVariable("tenant") String tenant);
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The parameter tenant of HeaderVariableClient.books cannot be annotated with both @Header and @GraphQLVariable")
    }

    void "@GraphQLOperation(useGet = true) on a mutation fails compilation"() {
        when:
        buildBeanDefinition('test.InvalidGetClient', TYPES + '''
            @io.micronaut.graphql.client.annotation.GraphQLClient("https://example.com")
            interface InvalidGetClient {
                @io.micronaut.graphql.client.annotation.GraphQLOperation(value = "mutation ($input: BookInput!) { addBook(input: $input) { title } }", useGet = true)
                Title addBook(BookInput input);
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@GraphQLOperation(useGet = true) is only supported for query operations, not mutation")
    }

    void "@defer marks deferred fields conditional and records defer = true"() {
        given:
        Files.writeString(clientDir.resolve("defer.graphqls"), SCHEMA + "\ndirective @defer(if: Boolean = true, label: String) on FRAGMENT_SPREAD | INLINE_FRAGMENT\n")

        when:
        def beanDef = buildBeanDefinition('test.DeferClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;
            import org.jspecify.annotations.Nullable;
            import reactor.core.publisher.Flux;

            @Serdeable
            record DeferredAuthor(String name) {}

            @Serdeable
            record DeferredBook(String id, String title, @Nullable DeferredAuthor author) {}

            @GraphQLClient(value = "https://example.com", schema = "defer.graphqls")
            interface DeferClient {
                @GraphQLOperation("query ($id: ID!) { book(id: $id) { id title ... @defer { author { name } } } }")
                Flux<DeferredBook> book(String id);
            }
            ''')
        def prepared = beanDef.getRequiredMethod("book", String).getAnnotation(PreparedOperation)

        then:
        prepared.booleanValue("defer").orElse(false)
    }

    void "only an operation that asks for incremental delivery, itself or through a fragment it spreads, records defer = true"() {
        given:
        Files.writeString(clientDir.resolve("defer-operations.graphqls"), SCHEMA + "\ndirective @defer(if: Boolean = true, label: String) on FRAGMENT_SPREAD | INLINE_FRAGMENT\n")

        when:
        def beanDef = buildBeanDefinition('test.DeferOperationsClient$Intercepted', '''
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;
            import org.jspecify.annotations.Nullable;
            import reactor.core.publisher.Flux;

            @Serdeable
            record DeferredAuthor(String name) {}

            @Serdeable
            record DeferredBook(String id, String title, @Nullable DeferredAuthor author) {}

            @Serdeable
            record PlainBook(String id, String title) {}

            @GraphQLClient(value = "https://example.com", schema = "defer-operations.graphqls")
            interface DeferOperationsClient {
                String DOCUMENT = "query Plain($id: ID!) { book(id: $id) { id title } }"
                        + " query Deferred($id: ID!) { book(id: $id) { id title ...Later } }"
                        + " fragment Later on Book { ... @defer { author { name } } }";

                @GraphQLOperation(value = DOCUMENT, operationName = "Plain")
                Flux<PlainBook> plain(String id);

                @GraphQLOperation(value = DOCUMENT, operationName = "Deferred")
                Flux<DeferredBook> deferred(String id);
            }
            ''')

        then:
        !beanDef.getRequiredMethod("plain", String).getAnnotation(PreparedOperation).booleanValue("defer").orElse(false)
        beanDef.getRequiredMethod("deferred", String).getAnnotation(PreparedOperation).booleanValue("defer").orElse(false)
    }

    void "a fragment on an interface or a union applies to a field whose every possible type has it: #condition on #field"() {
        given:
        Files.writeString(clientDir.resolve("interfaces.graphqls"), """
            type Query { resource: Resource! media: Media! node: Node! }
            interface Node { id: ID! }
            interface Resource implements Node { id: ID! url: String! }
            type Image implements Resource & Node { id: ID! url: String! }
            type Video implements Resource & Node { id: ID! url: String! }
            type Author implements Node { id: ID! }
            union Media = Image | Video
            """)
        String source = """
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;
            import org.jspecify.annotations.NonNull;

            @Serdeable
            record Item(@NonNull String id) {}

            @GraphQLClient(value = "https://example.com", schema = "interfaces.graphqls")
            interface InterfacesClient {
                @GraphQLOperation("{ $field { ... on $condition { id } } }")
                Item item();
            }
            """

        when:
        String failure = null
        try {
            buildBeanDefinition('test.InterfacesClient\$Intercepted', source)
        } catch (RuntimeException e) {
            failure = e.message
        }

        then:
        applies ? failure == null : failure.contains("may be left out of the response")

        where:
        field      | condition  || applies
        "resource" | "Node"     || true
        "media"    | "Node"     || true
        "media"    | "Resource" || true
        "node"     | "Resource" || false
        "resource" | "Image"    || false
    }

    void "an operation records whether a @stream of the list is its only incremental delivery: #document"() {
        given:
        Files.writeString(clientDir.resolve("stream.graphqls"), """
            directive @defer(if: Boolean! = true, label: String) on FRAGMENT_SPREAD | INLINE_FRAGMENT
            directive @stream(if: Boolean! = true, label: String, initialCount: Int = 0) on FIELD
            type Query { shelf: Shelf! }
            type Shelf { books: [Book!]! }
            type Book { id: ID! tags: [String!]! }
            """)

        when:
        def beanDef = buildBeanDefinition('test.StreamClient$Intercepted', """
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;
            import org.jspecify.annotations.Nullable;
            import reactor.core.publisher.Flux;
            import java.util.List;

            @Serdeable
            record StreamedBook(String id, @Nullable List<String> tags) {}

            @GraphQLClient(value = "https://example.com", schema = "stream.graphqls")
            interface StreamClient {
                @GraphQLOperation("$document")
                @GraphQLPath("shelf.books")
                Flux<StreamedBook> books();
            }
            """)
        def prepared = beanDef.getRequiredMethod("books").getAnnotation(PreparedOperation)

        then:
        prepared.booleanValue("elements").get()
        prepared.booleanValue("defer").get() == defer
        prepared.booleanValue("streamsElements").get() == streams

        where:
        document                                                                              || defer | streams
        "{ shelf { books { id tags } } }"                                                     || false | false
        "{ shelf { books @stream { id tags } } }"                                             || true  | true
        "{ shelf { ...S } } fragment S on Shelf { books @stream { id tags } }"                || true  | true
        "{ shelf { books @stream { id tags @stream } } }"                                     || true  | false
        "{ shelf { books @stream { id ... @defer { tags } } } }"                              || true  | false
        "{ shelf { ... @defer { books { id tags } } } }"                                      || true  | false
    }

    void "a deferred field may be non-null in what is given after the last payload, unless an error may take its place: #method"() {
        given:
        Files.writeString(clientDir.resolve("defer-results.graphqls"), SCHEMA + "\ndirective @defer(if: Boolean = true, label: String) on FRAGMENT_SPREAD | INLINE_FRAGMENT\n")

        when:
        def failure = null
        try {
            buildBeanDefinition('test.DeferResultsClient$Intercepted', """
                package test;

                import io.micronaut.graphql.client.GraphQLResponse;
                import io.micronaut.graphql.client.annotation.*;
                import io.micronaut.serde.annotation.Serdeable;
                import org.jspecify.annotations.NonNull;
                import org.jspecify.annotations.Nullable;
                import reactor.core.publisher.Flux;
                import reactor.core.publisher.Mono;

                @Serdeable
                record DeferredYear(String id, int year) {}

                @Serdeable
                record DeferredWriter(String id, @NonNull Author author) {}

                @Serdeable
                record Author(@NonNull String name) {}

                @GraphQLClient(value = "https://example.com", schema = "defer-results.graphqls")
                interface DeferResultsClient {
                    ${method}
                }
                """)
        } catch (RuntimeException e) {
            failure = e.message
        }

        then:
        problem == null ? failure == null : failure?.contains(problem)

        where:
        method                                                                   || problem
        BOOK_YEAR + "@Nullable DeferredYear book();"                             || null
        BOOK_YEAR + "java.util.concurrent.CompletionStage<DeferredYear> book();" || null
        BOOK_YEAR + "Mono<DeferredYear> book();"                                 || null
        BOOK_YEAR + "java.util.Optional<DeferredYear> book();"                   || null
        BOOK_AUTHOR + "@Nullable DeferredWriter book();"                         || null
        BOOKS_YEAR + "java.util.List<DeferredYear> books();"                     || null
        // the elements of the list are given once the last payload has arrived
        BOOKS_YEAR + "Flux<DeferredYear> books();"                               || null
        // the snapshots before it lack the field
        BOOK_YEAR + "Flux<DeferredYear> book();"                                 || "The field Book.year may be left out of the response"
        BOOKS_YEAR + "Flux<java.util.List<DeferredYear>> books();"               || "The field Book.year may be left out of the response"
        // a response has what arrived next to the errors of what did not
        BOOK_YEAR + "GraphQLResponse<DeferredYear> book();"                      || "The field Book.year may be left out of the response"
        BOOK_YEAR + "Mono<GraphQLResponse<DeferredYear>> book();"                || "The field Book.year may be left out of the response"
        BOOKS_YEAR + "Flux<GraphQLResponse<java.util.List<DeferredYear>>> books();" || "The field Book.year may be left out of the response"
        // a condition that is not of the delivery stays one
        '@GraphQLOperation("query ($y: Boolean!) { book(id: 1) { id ... @defer { year @include(if: $y) } } }") @Nullable DeferredYear book(boolean y);' || "The field Book.year may be left out of the response"
    }

    static final String BOOK_YEAR = '@GraphQLOperation("{ book(id: 1) { id ... @defer { year } } }") '
    static final String BOOK_AUTHOR = '@GraphQLOperation("{ book(id: 1) { id ... @defer { author { ... @defer { name } } } } }") '
    static final String BOOKS_YEAR = '@GraphQLOperation("{ books { id ... @defer { year } } }") '

    void "a field of a fragment deferred in a deferred fragment is not there when the outer one arrives"() {
        given:
        Files.writeString(clientDir.resolve("nested-defer.graphqls"), SCHEMA + "\ndirective @defer(if: Boolean = true, label: String) on FRAGMENT_SPREAD | INLINE_FRAGMENT\n")

        when: 'the inner fragment alone selects a field that the DTO requires'
        buildBeanDefinition('test.NestedDeferClient$Intercepted', nestedDefer("@NonNull"))

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The field Author.name may be left out of the response, as it is selected under @skip, @include, or @defer," +
            " or in a fragment on another type, but the property name of NestedAuthor is declared non-null")

        when: 'the DTO lets it be missing'
        def beanDef = buildBeanDefinition('test.NestedDeferClient$Intercepted', nestedDefer("@Nullable"))

        then:
        beanDef.getRequiredMethod("book", String).getAnnotation(PreparedOperation).booleanValue("defer").orElse(false)
    }

    static String nestedDefer(String nameAnnotation) {
        """
            package test;

            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;
            import org.jspecify.annotations.NonNull;
            import org.jspecify.annotations.Nullable;
            import reactor.core.publisher.Flux;

            @Serdeable
            record NestedAuthor($nameAnnotation String name) {}

            @Serdeable
            record NestedBook(String id, @Nullable NestedAuthor author) {}

            @GraphQLClient(value = "https://example.com", schema = "nested-defer.graphqls")
            interface NestedDeferClient {
                @GraphQLOperation("query (\$id: ID!) { book(id: \$id) { id ... @defer { author { ... @defer { name } } } } }")
                Flux<NestedBook> book(String id);
            }
            """
    }
}
