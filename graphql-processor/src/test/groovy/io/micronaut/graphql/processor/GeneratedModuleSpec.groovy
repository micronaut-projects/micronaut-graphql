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
import graphql.language.Node
import graphql.language.SDLDefinition
import graphql.schema.GraphQLSchema
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.SchemaPrinter
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.graphql.binding.GeneratedGraphQLModule
import io.micronaut.inject.visitor.VisitorContext
import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The classes that the processor generates for the definitions of a module's SDL files, which
 * the runtime builds the schema from instead of parsing the files.
 */
class GeneratedModuleSpec extends Specification {

    /**
     * An SDL file with every kind of definition, descriptions, comments, directives with
     * arguments, and default values of every kind.
     */
    static final String RICH = '''
        """
        The schema, described.
        """
        schema @tag(name: "root") {
            query: RootQuery
            mutation: RootMutation
        }

        extend schema @tag(name: "extended") {
            subscription: RootSubscription
        }

        "A tag, which repeats."
        directive @tag(name: String! = "default", "described argument" weight: Float = 1.5e3) repeatable on OBJECT | FIELD_DEFINITION | SCHEMA | ARGUMENT_DEFINITION | INTERFACE | UNION | ENUM | ENUM_VALUE | INPUT_OBJECT | INPUT_FIELD_DEFINITION | SCALAR

        directive @plain on FIELD

        # a comment on a scalar
        # on two lines
        scalar DateTime @specifiedBy(url: "https://example.com/date-time")

        extend scalar DateTime @tag(name: "scalar")

        """
            A block string with indentation,
              a deeper line,

            an empty line, "quotes", \\""" and unicode: é ✓ 😀
        """
        type RootQuery implements Node & Named @tag(name: "query") {
            "The node of an id"
            node(id: ID!): Node
            books(
                "how many"
                first: Int = 10
                after: String = null
                order: Order = TITLE
                filter: BookFilter = {title: "x", genres: [FICTION, HISTORY], nested: {min: -1, max: 2.25, flag: true, none: null}, list: [[1, 2], []]}
                tags: [String!]! = ["a", "b\\n\\"c\\u00e9"]
            ): [Book!]! @tag(name: "books", weight: -0.5)
            id: ID!
            name: String @deprecated(reason: "use node")
            alias: String
            # a comment on a field, which GraphQL Java takes for its description
            commented: String
        }

        type RootMutation {
            addBook(input: BookFilter!): Book
        }

        type RootSubscription {
            books: Book
        }

        "A node"
        interface Node {
            id: ID!
        }

        interface Named implements Node @tag(name: "named") {
            id: ID!
            name: String
        }

        extend interface Named {
            alias: String
        }

        type Book implements Node {
            id: ID!
            title: String!
            genre: Genre
            published: DateTime
            matrix: [[Int!]]!
        }

        extend type Book @tag(name: "book") {
            pages: Int
        }

        type Magazine {
            issue: Int
        }

        "Something to read"
        union Readable @tag(name: "union") = | Book | Magazine

        union Other = Book

        extend union Other = Magazine

        enum Genre @tag(name: "enum") {
            "Made up"
            FICTION @tag(name: "value")
            # a comment on an enum value
            HISTORY
            POETRY @deprecated
        }

        extend enum Genre {
            DRAMA
        }

        enum Order { TITLE YEAR }

        input BookFilter @tag(name: "input") {
            "a title"
            title: String = "untitled" @tag(name: "inputField")
            genres: [Genre!] = [FICTION]
            nested: Range
            list: [[Int]]
        }

        extend input BookFilter {
            year: Int = 2024
        }

        input Range {
            min: Int
            max: Float
            flag: Boolean = false
            none: String
        }
        '''

    void "the generated definitions of an SDL file are those that the parser builds"() {
        when:
        GeneratedGraphQLModule module = module("rich", ["graphql/schema.graphqls": RICH])

        then:
        module.id() == "rich"
        module.files() == ["graphql/schema.graphqls"] as String[]
        module.hashes() == [ModuleWriter.sha256(RICH)] as String[]
        sameDefinitions(module.definitions()[0], RICH)

        and: "the schema is the same, with the descriptions that comments give"
        print(registry(module.definitions()[0])) == print(new SchemaParser().parse(RICH))
        print(registry(module.definitions()[0])).contains('" a comment on a field, which GraphQL Java takes for its description"\n  commented: String')
    }

    void "the generated definitions of each SDL file of the repository are those that the parser builds"() {
        given:
        Path root = Paths.get("").toAbsolutePath().parent
        List<Path> files = Files.walk(root).withCloseable { stream ->
            stream.filter { Files.isRegularFile(it) }
                    .filter { path -> [".graphqls", ".gqls", ".graphql"].any { path.fileName.toString().endsWith(it) } }
                    .filter { path -> !root.relativize(path).toString().split("[/\\\\]").any { it in ["build", "node_modules", ".gradle", ".git"] } }
                    .sorted()
                    .toList()
        }.findAll { Path file ->
            // an SDL file, rather than the operations of a test
            try {
                new SchemaParser().parse(Files.readString(file))
                return true
            } catch (Exception ignored) {
                return false
            }
        }

        expect:
        files.size() > 10
        files.every { Path file ->
            String sdl = Files.readString(file)
            GeneratedGraphQLModule module = module("file", [(file.fileName.toString()): sdl])
            assert sameDefinitions(module.definitions()[0], sdl): file
            true
        }
    }

    void "a schema with 500 types and 5000 fields compiles in classes that the JVM loads"() {
        given:
        StringBuilder sdl = new StringBuilder("type Query {\n")
        500.times { sdl << "  type$it(id: ID!, \"the filter\" filter: String = \"x\"): Type$it\n" }
        sdl << "}\n"
        500.times { int type ->
            sdl << "\"\"\"\nThe type $type.\n\"\"\"\ntype Type$type {\n"
            10.times { sdl << "  \"Field $it of $type\"\n  field${type}_$it(arg: [Int!] = [1, 2, 3], other: Order = TITLE): [String!]!\n" }
            sdl << "}\n"
        }
        sdl << "enum Order { TITLE YEAR }\n"
        String schema = sdl.toString()

        when:
        Map<String, byte[]> classes = GeneratedModuleWriter.generate(null, "large", null, ["graphql/schema.graphqls": schema],
                ["graphql/schema.graphqls": ModuleWriter.sha256(schema)], [], [], [:], [], [], [])
        GeneratedGraphQLModule module = load(classes)

        then:
        sameDefinitions(module.definitions()[0], schema)
        print(registry(module.definitions()[0])) == print(new SchemaParser().parse(schema))
    }

    void "a schema too large for the constant pool of one class is split in several classes"() {
        given: "a schema with more distinct strings than a class can hold"
        StringBuilder sdl = new StringBuilder("type Query {\n")
        2000.times { sdl << "  type$it: Type$it\n" }
        sdl << "}\n"
        2000.times { int type ->
            sdl << "type Type$type {\n"
            10.times { sdl << "  \"The description of field $it of type $type\"\n  field${type}_$it: String\n" }
            sdl << "}\n"
        }
        String schema = sdl.toString()

        when:
        Map<String, byte[]> classes = GeneratedModuleWriter.generate(null, "huge", null, ["graphql/schema.graphqls": schema],
                ["graphql/schema.graphqls": ModuleWriter.sha256(schema)], [], [], [:], [], [], [])
        GeneratedGraphQLModule module = load(classes)

        then:
        classes.size() > 1
        sameDefinitions(module.definitions()[0], schema)

        and: "the other classes are named so that no module's class can have their names, whatever its id"
        classes.keySet().drop(1).every { it.startsWith(GeneratedModuleWriter.className("huge") + '$') }
    }

    void "a module of 10,000 SDL files, more than the code of one method can list, compiles in a few classes that the JVM loads"() {
        given:
        Map<String, String> files = [:]
        files["graphql/schema.graphqls"] = "type Query { a: Int }"
        9999.times { files["graphql/types/type" + it + ".graphqls"] = "type Type" + it + " { field" + it + ": String }" }
        Map<String, String> hashes = files.collectEntries { path, content -> [path, ModuleWriter.sha256(content)] }

        when:
        Map<String, byte[]> classes = GeneratedModuleWriter.generate(null, "many", "graphql", files, hashes, [], [], [:], [], [], [])
        GeneratedGraphQLModule module = load(classes)

        then:
        module.files().length == 10_000
        module.definitions().length == 10_000
        module.definitions()[9999][0].name == "Type9998"

        and: "the methods of the files fill each class before another is added, rather than one class each"
        classes.size() <= 10
    }

    void "a module whose class cannot be generated fails the compilation, and one whose SDL file does not parse is left to the validation"() {
        given:
        VisitorContext context = Mock(VisitorContext)

        when: "the digest of a file is missing"
        boolean written = GeneratedModuleWriter.write(context, "broken", null, ["graphql/schema.graphqls": "type Query { a: Int }"], [:],
                [], [], [:], [], [], [])

        then:
        !written
        1 * context.fail({ it.startsWith("The GraphQL schema of the module cannot be generated as code: ") }, _)

        when: "a file does not parse"
        written = GeneratedModuleWriter.write(context, "unparsed", null, ["graphql/schema.graphqls": "type Query {"],
                ["graphql/schema.graphqls": "x"], [], [], [:], [], [], [])

        then:
        !written
        0 * context.fail(*_)
    }

    void "a description longer than a constant of a class file is built from several constants"() {
        given:
        String description = "é" * 40_000
        String schema = "type Query {\n  \"$description\"\n  books: [String]\n}\n"

        when:
        GeneratedGraphQLModule module = module("long", ["graphql/schema.graphqls": schema])

        then:
        sameDefinitions(module.definitions()[0], schema)
        module.definitions()[0][0].fieldDefinitions[0].description.content == description
    }

    void "comments on a definition, more lines than the code of one method can store, are built in several methods"() {
        given: "a type with 10,000 lines of comments, more than the 64 KB of code of a method can store in an array"
        List<String> lines = (0..<10_000).collect { " line $it of the comments on the query type".toString() }
        String schema = lines.collect { "#$it\n" }.join("") + "type Query {\n  books: [String]\n}\n"

        when:
        GeneratedGraphQLModule module = module("commented", ["graphql/schema.graphqls": schema])

        then:
        sameDefinitions(module.definitions()[0], schema)
        module.definitions()[0][0].comments*.content == lines

        and: "GraphQL Java takes the comments for the description of the type"
        new SchemaGenerator().makeExecutableSchema(registry(module.definitions()[0]), RuntimeWiring.MOCKED_WIRING)
                .getObjectType("Query").description == lines.join("\n")
    }

    void "the generated classes do not depend on the order of anything but the module"() {
        expect:
        GeneratedModuleWriter.generate(null, "rich", null, ["graphql/schema.graphqls": RICH], ["graphql/schema.graphqls": "x"], [], ["A.B=C"], ["a.B": "C"], [], [], ["a.Api"])
                .collectEntries { name, bytes -> [name, bytes.encodeHex().toString()] } ==
                GeneratedModuleWriter.generate(null, "rich", null, ["graphql/schema.graphqls": RICH], ["graphql/schema.graphqls": "x"], [], ["A.B=C"], ["a.B": "C"], [], [], ["a.Api"])
                        .collectEntries { name, bytes -> [name, bytes.encodeHex().toString()] }
    }

    void "the definitions of two modules merge as their parsed files do"() {
        given:
        String library = "type Query { books: [Book!]! } type Book { title: String! } enum Genre { FICTION }"
        String application = "extend type Query { count: Int! } extend type Book { pages: Int } extend enum Genre { HISTORY }"

        when:
        TypeDefinitionRegistry generated = registry(module("library", ["graphql/schema.graphqls": library]).definitions()[0])
                .merge(registry(module("application", ["graphql/app.graphqls": application]).definitions()[0]))
        TypeDefinitionRegistry parsed = new SchemaParser().parse(library).merge(new SchemaParser().parse(application))

        then:
        print(generated) == print(parsed)
    }

    void "the module lists its files, enum values, bound properties, classes and resolver methods"() {
        when:
        GeneratedGraphQLModule module = load(GeneratedModuleWriter.generate(null, "listed", "graphql",
                ["a.graphqls": "type Query { a: Int }", "b.graphqls": "extend type Query { b: Int }"],
                ["a.graphqls": "1", "b.graphqls": "2"],
                [new GeneratedModuleWriter.Resolver("app.Api", "a", ["java.lang.String", "int[]"], "query", null, "a", false, false),
                 new GeneratedModuleWriter.Resolver("app.Api", "b", [], null, "Book", "b", true, false)],
                ["Genre.FICTION=NOVEL"], ["app.Writer": "Author", "app.Book": "Book", "app.Shelf\$Entry": "Entry"], ["app.Book#name=title"], ["BookInput|app.BookInput#name=title"], ["app.Api"]))

        then:
        module.files() == ["a.graphqls", "b.graphqls"] as String[]
        module.root() == "graphql"
        module.hashes() == ["1", "2"] as String[]
        module.definitions().length == 2
        module.definitions()[1][0].name == "Query"
        module.enumValues() == ["Genre.FICTION=NOVEL"] as String[]
        module.typeNames() == ["app.Book=Book", "app.Shelf\$Entry=Entry", "app.Writer=Author"] as String[]
        module.fieldProperties() == ["app.Book#name=title"] as String[]
        module.inputProperties() == ["BookInput|app.BookInput#name=title"] as String[]
        module.apis() == ["app.Api"] as String[]
        module.resolvers().length == 2
        with(module.resolvers()[0]) {
            beanType() == "app.Api"
            method() == "a"
            parameterTypes() == ["java.lang.String", "int[]"] as String[]
            operation() == "query"
            typeName() == null
            field() == "a"
            !batched()
        }
        with(module.resolvers()[1]) {
            operation() == null
            typeName() == "Book"
            batched()
        }
    }

    void "a module without classes of object types lists none, as one compiled by an older processor"() {
        expect:
        module("untyped", ["graphql/schema.graphqls": "type Query { a: Int }"]).typeNames() == new String[0]
    }

    private static GeneratedGraphQLModule module(String id, Map<String, String> files) {
        Map<String, String> hashes = files.collectEntries { path, content -> [path, ModuleWriter.sha256(content)] }
        return load(GeneratedModuleWriter.generate(null, id, null, files, hashes, [], [], [:], [], [], []))
    }

    private static GeneratedGraphQLModule load(Map<String, byte[]> classes) {
        ClassLoader loader = new ClassLoader(GeneratedModuleSpec.classLoader) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = classes[name]
                if (bytes == null) {
                    throw new ClassNotFoundException(name)
                }
                return defineClass(name, bytes, 0, bytes.length)
            }
        }
        return (GeneratedGraphQLModule) loader.loadClass(classes.keySet().first()).getDeclaredConstructor().newInstance()
    }

    private static TypeDefinitionRegistry registry(SDLDefinition<?>[] definitions) {
        TypeDefinitionRegistry registry = new TypeDefinitionRegistry()
        definitions.each { registry.add(it).ifPresent { throw new IllegalStateException(it.toString()) } }
        return registry
    }

    private static String print(TypeDefinitionRegistry registry) {
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING)
        return new SchemaPrinter(SchemaPrinter.Options.defaultOptions().includeSchemaDefinition(true).includeDirectives(true)).print(schema)
    }

    /**
     * Compares the generated definitions with those that the parser builds: printed, and node by
     * node, with their descriptions and comments.
     */
    private static boolean sameDefinitions(SDLDefinition<?>[] generated, String sdl) {
        List<SDLDefinition<?>> parsed = GeneratedModuleWriter.parse(sdl)
        assert AstPrinter.printAst(new Document(generated.toList())) == AstPrinter.printAst(new Document(parsed))
        assert generated.length == parsed.size()
        for (int i = 0; i < generated.length; i++) {
            sameNode(generated[i], parsed[i])
        }
        return true
    }

    private static void sameNode(Node<?> generated, Node<?> parsed) {
        assert generated.class == parsed.class
        assert generated.isEqualTo(parsed): "$generated != $parsed"
        if (parsed.metaClass.respondsTo(parsed, "getDescription")) {
            assert generated.description?.content == parsed.description?.content
            assert generated.description?.multiLine == parsed.description?.multiLine
        }
        if (parsed instanceof SDLDefinition || parsed instanceof graphql.language.FieldDefinition
                || parsed instanceof graphql.language.InputValueDefinition || parsed instanceof graphql.language.EnumValueDefinition) {
            assert generated.comments*.content == parsed.comments*.content
        }
        assert generated.children.size() == parsed.children.size()
        for (int i = 0; i < parsed.children.size(); i++) {
            sameNode(generated.children[i], parsed.children[i])
        }
    }
}
