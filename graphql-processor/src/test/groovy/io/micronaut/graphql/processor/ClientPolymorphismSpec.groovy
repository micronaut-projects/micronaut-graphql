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
import io.micronaut.inject.BeanDefinition
import spock.lang.TempDir
import spock.lang.Timeout
import spock.lang.Unroll

import javax.tools.Diagnostic
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class ClientPolymorphismSpec extends AbstractTypeElementSpec {

    static final String SCHEMA = '''
        type Query { node: Node nodes: [[Node!]!] thing: Thing things: [Thing!]! book: Book find(q: String): Node shelf: Shelf }
        type Shelf { id: ID! item: Node }
        interface Node { id: ID! }
        type Book implements Node { id: ID! title: String related: [Thing!] }
        type Film implements Node { id: ID! minutes: Int }
        union Thing = Book | Film
        type Subscription { changed: Node }
        directive @defer(if: Boolean = true, label: String) on FRAGMENT_SPREAD | INLINE_FRAGMENT
        '''

    static final String INFO = '@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename") '

    static final String NAMED = INFO + '''
        @JsonSubTypes({@JsonSubTypes.Type(value = B.class, name = "Book"), @JsonSubTypes.Type(value = F.class, name = "Film")})
        @Serdeable sealed interface Named permits B, F {}
        @Serdeable record B(String id, @Nullable String title) implements Named {}
        @Serdeable record F(String id, @Nullable Integer minutes) implements Named {}
        '''

    static final String SEALED = INFO + '''
        @Serdeable sealed interface Named permits SB, SF {}
        @Serdeable @JsonTypeName("Book") record SB(String id) implements Named {}
        @Serdeable @JsonTypeName("Film") record SF(String id) implements Named {}
        '''

    static final String PARTIAL = '''
        @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename", defaultImpl = Other.class)
        @JsonSubTypes(@JsonSubTypes.Type(value = DB.class, name = "Book"))
        @Serdeable interface Named {}
        @Serdeable record DB(String id) implements Named {}
        @Serdeable record Other(String id) implements Named {}
        '''

    static final String NESTED = INFO + '''
        @Serdeable sealed interface Named permits SB, SF {}
        @Serdeable @JsonTypeName("Book") record SB(String id, java.util.@Nullable List<Named> related) implements Named {}
        @Serdeable @JsonTypeName("Film") record SF(String id) implements Named {}
        '''

    static final String PREPARED = "io.micronaut.graphql.client.interceptor.PreparedOperation"

    static final String LIST = "java.util.List<Named>"

    static final String SHELF = SEALED + '@Serdeable record Shelf(@Nullable Named item) {}'

    // description, types, return type, document, the document sent
    static final List<List<String>> TYPENAME_ADDED = [
        ["listed subtypes",
            NAMED, "Named",
            "{ node { id ... on Book { title } ... on Film { minutes } } }",
            "{ node { __typename id ... on Book { title } ... on Film { minutes } } }"],
        ["no spaces",
            SEALED, "Named",
            "{node{id}}",
            "{node{__typename id}}"],
        ["a list of a union",
            SEALED, LIST,
            "{ things { ... on Book { id } ... on Film { id } } }",
            "{ things { __typename ... on Book { id } ... on Film { id } } }"],
        ["a type that lacks it",
            SEALED, "Named",
            "{ thing { ... on Book { __typename id } ... on Film { id } } }",
            "{ thing { __typename ... on Book { __typename id } ... on Film { id } } }"],
        ["beside a spread fragment",
            SEALED, "Named",
            "{ node { ...N } }\nfragment N on Node { id }\n",
            "{ node { __typename ...N } }\nfragment N on Node { id }\n"],
        ["inside a fragment",
            SHELF, "Shelf",
            "{ shelf { ...S } } fragment S on Shelf { item { id } }",
            "{ shelf { ...S } } fragment S on Shelf { item { __typename id } }"],
        ["a field selected twice",
            NAMED, "Named",
            "{ node { id } node { ... on Book { title } } }",
            "{ node { __typename id } node { __typename ... on Book { title } } }"],
        ["beside a deferred fragment",
            NAMED, "Named",
            "{ node { id ... @defer { ... on Book { title } } } }",
            "{ node { __typename id ... @defer { ... on Book { title } } } }"],
        ["comments, tabs and CRLF",
            SEALED, "Named",
            "# the node {\r\nquery {\r\n\tnode # {\r\n\t{\r\n\t\tid # keep\r\n\t}\r\n}\r\n",
            "# the node {\r\nquery {\r\n\tnode # {\r\n\t{ __typename\r\n\t\tid # keep\r\n\t}\r\n}\r\n"],
        ["CR line ends",
            SEALED, "Named",
            "query {\r  node {\r    id\r  }\r}\r",
            "query {\r  node { __typename\r    id\r  }\r}\r"],
        ["characters outside the basic plane",
            SEALED, "Named",
            '{ find(q: "\uD83D\uDE00\uD83D\uDE00") { id } }',
            '{ find(q: "\uD83D\uDE00\uD83D\uDE00") { __typename id } }'],
        ["a block string of several lines",
            SEALED, "Named",
            '{ find(q: """\n\uD83D\uDE00\n""") { id } }',
            '{ find(q: """\n\uD83D\uDE00\n""") { __typename id } }'],
        ["nested in a list of a subtype",
            NESTED, LIST,
            "{ things { ... on Book { id related { ... on Book { id } ... on Film { id } } } ... on Film { id } } }",
            "{ things { __typename ... on Book { id related { __typename ... on Book { id } ... on Film { id } } } ... on Film { id } } }"],
        ["nested in a subtype that no type lists",
            NESTED.replace("sealed interface Named permits SB, SF", "interface Named"), LIST,
            "{ things { ... on Book { id related { ... on Film { id } } } } }",
            "{ things { __typename ... on Book { id related { __typename ... on Film { id } } } } }"],
        ["nested in a concrete class",
            SHELF, "Shelf",
            "{ shelf { item { id } } }",
            "{ shelf { item { __typename id } } }"],
        ["only the chosen operation",
            SEALED, "Named",
            "query A { node { id } }\nquery B { node { id } }",
            "query A { node { __typename id } }\nquery B { node { id } }"],
        ["beside one under a condition",
            SEALED, "Named",
            "query (\$a: Boolean!) { node { id __typename @include(if: \$a) } }",
            "query (\$a: Boolean!) { node { __typename id __typename @include(if: \$a) } }"],
        ["only in the fragments on each type",
            SEALED, "Named",
            "{ thing { ... on Book { __typename id } ... on Film { __typename id } } }",
            "{ thing { __typename ... on Book { __typename id } ... on Film { __typename id } } }"],
        ["an object type read into an interface",
            SEALED, "Named",
            "{ book { id } }",
            "{ book { __typename id } }"],
        ["a concrete subtype, whose @JsonTypeInfo Jackson Databind inherits",
            SEALED, "SB",
            "{ book { id } }",
            "{ book { __typename id } }"],
        ["a list of lists",
            SEALED, "java.util.List<java.util.List<Named>>",
            "{ nodes { id } }",
            "{ nodes { __typename id } }"],
        ["a list of a wildcard",
            SEALED, "java.util.List<? extends Named>",
            "{ things { ... on Book { id } } }",
            "{ things { __typename ... on Book { id } } }"],
        ["a map of the fields",
            SEALED, "java.util.Map<String, Named>",
            "{ a: node { id } b: book { id } }",
            "{ a: node { __typename id } b: book { __typename id } }"],
        ["a fragment in a fragment",
            SHELF, "Shelf",
            "{ shelf { ...S } } fragment S on Shelf { ...T } fragment T on Shelf { item { ...N } } fragment N on Node { id }",
            "{ shelf { ...S } } fragment S on Shelf { ...T } fragment T on Shelf { item { __typename ...N } } fragment N on Node { id }"],
        ["a generic result",
            SEALED + INFO + """
                @Serdeable sealed interface Result<T> permits Found, Lost {}
                @Serdeable @JsonTypeName("Shelf") record Found<V>(@Nullable V item) implements Result<V> {}
                @Serdeable @JsonTypeName("Film") record Lost<V>(@Nullable V other) implements Result<V> {}
                """, "Result<Named>",
            "{ shelf { item { id } } }",
            "{ shelf { __typename item { __typename id } } }"],
        ["nested in a type read by another property",
            SEALED + """
                @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "kind") @JsonSubTypes(@JsonSubTypes.Type(value = OneShelf.class, name = "one"))
                @Serdeable interface AnyShelf {}
                @Serdeable record OneShelf(@Nullable Named item) implements AnyShelf {}
                """, "AnyShelf",
            "{ shelf { kind: id item { id } } }",
            "{ shelf { kind: id item { __typename id } } }"],
        ["under @skip",
            SEALED, "Named",
            "query (\$a: Boolean!) { node { id __typename @skip(if: \$a) } }",
            "query (\$a: Boolean!) { node { __typename id __typename @skip(if: \$a) } }"],
        ["a defaultImpl",
            PARTIAL, "Named",
            "{ node { id } }",
            "{ node { __typename id } }"],
        ["a @DefaultImplementation",
            "@io.micronaut.context.annotation.DefaultImplementation(SB.class) " + SEALED, "Named",
            "{ node { id } }",
            "{ node { __typename id } }"],
        ["a class name",
            SEALED.replace("Id.NAME", "Id.CLASS"), "Named",
            "{ node { id } }",
            "{ node { __typename id } }"],
        ["a mixin",
            SEALED.replace(INFO, "").replace("@Serdeable sealed", "sealed") + INFO + """interface Mixin {}
                @io.micronaut.serde.annotation.SerdeImport(value = Named.class, mixin = Mixin.class) class Imports {}""", "Named",
            "{ node { id } }",
            "{ node { __typename id } }"],
        ["the property says how its value is read",
            "@Serdeable interface Named {} @Serdeable record Shelf(" + INFO + "@Nullable Named item) {}", "Shelf",
            "{ shelf { item { id } } }",
            "{ shelf { item { __typename id } } }"],
        ["an interface whose subtypes are not known",
            SEALED.replace("sealed interface Named permits SB, SF", "interface Named"), "Named",
            "{ node { id } }",
            "{ node { __typename id } }"]
    ]

    @TempDir
    Path clientDir

    JavaParser lastParser

    void setup() {
        Files.writeString(clientDir.resolve("schema.graphqls"), SCHEMA)
    }

    @Unroll
    void "a result that can be read compiles without a warning: #description"() {
        when:
        build(types, method)

        then:
        warnings() == []

        where:
        description                        | types   | method
        "listed subtypes"                  | NAMED   | '@GraphQLOperation("{ node { __typename id ... on Book { title } ... on Film { minutes } } }") @Nullable Named named();'
        "permitted subtypes"               | SEALED  | '@GraphQLOperation("{ node { __typename id } }") @Nullable Named named();'
        "a list of a union"                | NAMED   | '@GraphQLOperation("{ things { __typename ... on Book { id title } ... on Film { id minutes } } }") java.util.List<Named> things();'
        "a named fragment"                 | SEALED  | '@GraphQLOperation("{ node { ...N } } fragment N on Node { __typename id }") @Nullable Named named();'
        "an object type with its subtype"  | SEALED  | '@GraphQLOperation("{ book { __typename id } }") @Nullable Named book();'
        "a deduced subtype"                | '@JsonTypeInfo(use = JsonTypeInfo.Id.DEDUCTION) @Serdeable sealed interface Named permits X {} @Serdeable record X(String id) implements Named {}' | '@GraphQLOperation("{ node { id } }") @Nullable Named named();'
    }

    @Unroll
    void "__typename is added where the result is read by it: #description"() {
        when:
        def operation = compile(types, returnType, document)

        then:
        operation.stringValue(PREPARED, "document").get() == sent
        operation.stringValue(PREPARED, "sha256").get() == sha256(sent)
        lastParser.diagnosticCollector.diagnostics.any {
            // javac puts the source of the method after the first line of a message
            String note = it.getMessage(Locale.ROOT)
            it.kind == Diagnostic.Kind.NOTE && note.contains("PolyClient.named sends its document with __typename added:")
                && sent.readLines().every { line -> note.contains(line) }
        }

        where:
        description << TYPENAME_ADDED*.get(0)
        types << TYPENAME_ADDED*.get(1)
        returnType << TYPENAME_ADDED*.get(2)
        document << TYPENAME_ADDED*.get(3)
        sent << TYPENAME_ADDED*.get(4)
    }

    void "__typename is added beside a deferred one, for a response that may lack that fragment"() {
        when:
        def operation = build(SEALED,
            '@GraphQLOperation("{ node { id ... @defer { __typename } } }") io.micronaut.graphql.client.GraphQLResponse<Named> named();')
            .getRequiredMethod("named")

        then:
        operation.stringValue(PREPARED, "document").get() == "{ node { __typename id ... @defer { __typename } } }"
    }

    @Unroll
    void "a document that needs nothing is sent byte for byte as written: #description"() {
        when:
        def operation = compile(types, "Named", document)

        then:
        operation.stringValue(PREPARED, "document").get() == document
        operation.stringValue(PREPARED, "sha256").get() == sha256(document)

        where:
        description           | types   | document
        "already selected"    | SEALED  | "# c\r\n{  node{ __typename,id }  }\n\n"
        "from a fragment"     | SEALED  | "{ node { ...N } } fragment N on Node { __typename id }"
        "another property"    | SEALED.replace('property = "__typename"', 'property = "id"') | "{ node { __typename: id } }"
        "no @JsonTypeInfo"    | '@Serdeable interface Named {}' | "{ node { id } }"
        "a deduced subtype"   | '@JsonTypeInfo(use = JsonTypeInfo.Id.DEDUCTION) @Serdeable sealed interface Named permits X {} @Serdeable record X(String id) implements Named {}' | "{ node { id } }"
        "a concrete class"    | '@Serdeable record Named(String id) {}' | "{ node { id } }"
    }

    @Unroll
    void "another field cannot take the alias __typename that a result is read by: #document"() {
        when:
        compile(SEALED, "Named", document)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The GraphQL document of PolyClient.named gives the key __typename, by which the client tells the class of a value, to another field. Choose another alias")

        where:
        document << [
            "{ node { __typename: id } }",
            "{ node { ... on Book { __typename: id } } }",
            "{ node { ...N } } fragment N on Node { __typename: id }"
        ]
    }

    @Unroll
    void "the alias __typename in a value that no type name is read from is left alone: #returnType"() {
        when:
        def operation = compile(types, returnType, "{ node { __typename: id } }")

        then:
        operation.stringValue(PREPARED, "document").get() == "{ node { __typename: id } }"

        where:
        returnType                        | types
        "java.util.Map<String, Object>"   | ""
        "Named"                           | '@Serdeable record Named(@Nullable String __typename) {}'
    }

    void "__typename is not added to the root of a subscription"() {
        when:
        def operation = build(SEALED.replace("String id) implements Named {}\n        @", "@Nullable Named changed) implements Named {}\n        @"),
            '@GraphQLOperation("subscription { changed { id } }") @GraphQLPath("") reactor.core.publisher.Flux<Named> named();')
            .getRequiredMethod("named")

        then:
        operation.stringValue(PREPARED, "document").get() == "subscription { changed { __typename id } }"
    }

    void "__typename is added below the root of a subscription"() {
        when:
        def operation = build(SEALED,
            '@GraphQLOperation("subscription { changed { id } }") reactor.core.publisher.Flux<Named> named();')
            .getRequiredMethod("named")

        then:
        operation.stringValue(PREPARED, "document").get() == "subscription { changed { __typename id } }"
    }

    void "__typename is added along a @GraphQLPath"() {
        when:
        def operation = build(SEALED,
            '@GraphQLOperation("{ shelf { item { id } } }") @GraphQLPath("shelf.item") @Nullable Named named();')
            .getRequiredMethod("named")

        then:
        operation.stringValue(PREPARED, "document").get() == "{ shelf { item { __typename id } } }"
    }

    void "a file that two methods use is changed only for the one that needs it"() {
        given:
        Files.writeString(clientDir.resolve("op.graphql"), "{ node { ...N } } fragment N on Node { id }")

        when:
        def definition = build(SEALED + '@Serdeable record Plain(String id) {}',
            '@GraphQLOperation(documentName = "op") @Nullable Named named(); '
                + '@GraphQLOperation(documentName = "op") @Nullable Plain plain();')

        then:
        definition.getRequiredMethod("named").stringValue(PREPARED, "document").get() == "{ node { __typename ...N } } fragment N on Node { id }"
        definition.getRequiredMethod("plain").stringValue(PREPARED, "document").get() == "{ node { ...N } } fragment N on Node { id }"
    }

    void "a possible type without a subtype is not reported, as a model may leave types out"() {
        given:
        String only = INFO + '''
            @Serdeable sealed interface Named permits SB {}
            @Serdeable @JsonTypeName("Book") record SB(String id) implements Named {}
            '''

        when:
        build(only, '@GraphQLOperation("{ node { __typename id } }") @Nullable Named named();')

        then:
        warnings() == []

        when:
        build(PARTIAL, '@GraphQLOperation("{ node { __typename id } }") @Nullable Named named();')

        then:
        warnings() == []
    }

    void "a subtype named for no object type of the schema is a warning"() {
        when:
        build(SEALED, '@GraphQLOperation("{ book { __typename id } }") @Nullable Named book();')

        then:
        warnings() == []

        when:
        build(INFO + '''
            @Serdeable sealed interface Named permits SB, SM {}
            @Serdeable @JsonTypeName("Book") record SB(String id) implements Named {}
            @Serdeable record SM(String id) implements Named {}
            ''', '@GraphQLOperation("{ book { __typename id } }") @Nullable Named book();')

        then:
        warnings() == ["The result of PolyClient.book is read into a subtype of test.Named by __typename, but the schema has no object type SM (test.SM). Give the subtype the name of its object type with @JsonSubTypes or @JsonTypeName"]
    }

    void "a nested class without a name is named with its outer class"() {
        when:
        build(INFO + '''
            @JsonSubTypes(@JsonSubTypes.Type(Outer.Book.class))
            @Serdeable interface Named {}
            class Outer {
                @Serdeable record Book(String id) implements Named {}
            }
            ''', '@GraphQLOperation("{ book { __typename id } }") @Nullable Named book();')

        then:
        warnings().size() == 1
        warnings()[0].contains('no object type Outer$Book (test.Outer$Book)')
    }

    void "the default class needs no object type of its name"() {
        when:
        build(INFO.replace('"__typename"', '"__typename", defaultImpl = Unknown.class') + '''
            @Serdeable sealed interface Named permits SB, Unknown {}
            @Serdeable @JsonTypeName("Book") record SB(String id) implements Named {}
            @Serdeable record Unknown() implements Named {}
            ''', '@GraphQLOperation("{ node { id } }") @Nullable Named named();')

        then:
        warnings() == []
    }

    void "nothing is added without a schema"() {
        when:
        def operation = buildBeanDefinition('test.PolyClient$Intercepted', source(SEALED, '@GraphQLOperation("{ node { id } }") @Nullable Named named();')
            .replace('"https://example.com"', 'value = "https://example.com", schema = ""')).getRequiredMethod("named")

        then:
        operation.stringValue(PREPARED, "document").get() == "{ node { id } }"
    }

    void "the subtypes that a concrete subtype lists are known"() {
        when:
        build(INFO + '''
            @Serdeable sealed interface Named permits SB {}
            @Serdeable @JsonTypeName("Book") @JsonSubTypes(@JsonSubTypes.Type(value = SF.class, name = "Film"))
            non-sealed class SB implements Named {}
            @Serdeable class SF extends SB {}
            ''', '@GraphQLOperation("{ node { __typename id } }") @Nullable Named named();')

        then:
        warnings() == []
    }

    @Timeout(60)
    void "each type is checked once for each selection set, however deep they nest"() {
        given:
        int depth = 40
        Files.writeString(clientDir.resolve("schema.graphqls"), nestedSchema(12))
        String selection = "id " + "next { id " * depth + "}" * depth

        when:
        def operation = build(nestedTypes(10), "@GraphQLOperation(\"{ node { $selection } }\") @Nullable Named named();")
            .getRequiredMethod("named")

        then:
        operation.stringValue(PREPARED, "document").get().count("__typename") == depth + 1
    }

    private static String nestedSchema(int types) {
        "type Query { node: Node } interface Node { id: ID! next: Node! }\n" +
            (0..<types).collect { "type T$it implements Node { id: ID! next: Node! }" }.join("\n")
    }

    private static String nestedTypes(int types) {
        INFO + "@Serdeable sealed interface Named permits ${(0..<types).collect { "S$it" }.join(', ')} {}\n" +
            (0..<types).collect { "@Serdeable @JsonTypeName(\"T$it\") record S$it(String id, @Nullable Named next) implements Named {}" }.join("\n")
    }

    private List<String> warnings() {
        lastParser.diagnosticCollector.diagnostics
            .findAll { it.kind in [Diagnostic.Kind.WARNING, Diagnostic.Kind.MANDATORY_WARNING] && it.getMessage(Locale.ROOT).startsWith("The ") }
            .collect { it.getMessage(Locale.ROOT) }
    }

    @Override
    protected JavaParser newJavaParser() {
        lastParser = new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> options = new LinkedHashSet<>(super.getCompilerOptions())
                options << "-A" + GraphQLClientVisitor.CLIENT_DIR_OPTION + "=" + clientDir
                return options
            }
        }
        return lastParser
    }

    private def compile(String types, String returnType, String document) {
        Files.writeString(clientDir.resolve("op.graphql"), document)
        build(types, operation(returnType, document)).executableMethods.find { it.name == "named" }
    }

    private static String operation(String returnType, String document) {
        String operationName = document.startsWith("query A") ? ', operationName = "A"' : ""
        String nullable = returnType.startsWith("java.") ? "" : "@Nullable "
        String parameters = document.contains('$a') ? "boolean a" : ""
        "@GraphQLOperation(documentName = \"op\"$operationName) $nullable$returnType named($parameters);"
    }

    private static String sha256(String text) {
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes("UTF-8")))
    }

    private BeanDefinition<?> build(String types, String method) {
        buildBeanDefinition('test.PolyClient$Intercepted', source(types, method))
    }

    private String source(String types, String method) {
        '''
            package test;

            import com.fasterxml.jackson.annotation.*;
            import io.micronaut.graphql.client.annotation.*;
            import io.micronaut.serde.annotation.Serdeable;
            import org.jspecify.annotations.Nullable;
            ''' + types + '''
            @GraphQLClient("https://example.com")
            interface PolyClient {
                ''' + method + '''
            }
            '''
    }
}
