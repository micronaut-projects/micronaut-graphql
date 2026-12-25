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
        type Query { node: Node nodes: [[Node!]!] thing: Thing things: [Thing!]! book: Book find(q: String): Node shelf: Shelf events: Subscription }
        type Shelf { id: ID! item: Node items: [Node] }
        interface Node { id: ID! near: Node }
        type Book implements Node { id: ID! near: Node title: String related: [Thing!] }
        type Film implements Node { id: ID! near: Node minutes: Int related: [Thing!] }
        union Thing = Book | Film
        type Subscription { changed: Node }
        directive @stream(if: Boolean = true, label: String, initialCount: Int = 0) on FIELD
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

    static final String STRICT_MAP = '''
        @JsonIgnoreProperties(ignoreUnknown = false) @Serdeable class Strict {
            private String id; public String getId() { return id; } public void setId(String id) { this.id = id; } }
        @Serdeable record Data(''' + INFO + 'java.util.@Nullable Map<String, Strict> shelf) {}'

    // a type with the property item that is read by the type name, and one that refuses the type name there
    static final String SHELVES = SHELF + '''
        @JsonIgnoreProperties(ignoreUnknown = false) @Serdeable record Strict(String id) {}
        @Serdeable record StrictShelf(@Nullable Strict item) {}
        @Serdeable record Shelves(@Nullable Shelf left, @Nullable StrictShelf right) {}
        '''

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
        ["beside a spread fragment",
            SEALED, "Named",
            "{ node { ...N } }\nfragment N on Node { id }\n",
            "{ node { __typename ...N } }\nfragment N on Node { id }\n"],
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
        ["an object type read into an interface",
            SEALED, "Named",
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
        ["@JsonTypeInfo on a custom annotation",
            SEALED.replace(INFO, "@Polymorphic ") + "@JacksonAnnotationsInside " + INFO
                + "@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @interface Polymorphic {}", "Named",
            "{ node { id } }",
            "{ node { __typename id } }"],
        ["a concrete class with its own @JsonTypeInfo, which may have subtypes",
            INFO + "@Serdeable class Named { private String id; public String getId() { return id; } public void setId(String id) { this.id = id; } }", "Named",
            "{ node { id } }",
            "{ node { __typename id } }"],
        ["an alias in the fragment on one type only",
            SEALED, "Named",
            "{ thing { ... on Book { __typename id } ... on Film { id } } }",
            "{ thing { __typename ... on Book { __typename id } ... on Film { id } } }"],
        ["an interface whose subtypes are not known",
            SEALED.replace("sealed interface Named permits SB, SF", "interface Named"), "Named",
            "{ node { id } }",
            "{ node { __typename id } }"],
        ["a fragment that another class reads without it",
            SHELVES, "Shelves",
            "{ left: shelf { ...F } right: shelf { ...F } } fragment F on Shelf { item { id } }",
            "{ left: shelf { ...F_2 } right: shelf { ...F } } fragment F on Shelf { item { id } }\nfragment F_2 on Shelf { item { __typename id } }"],
        ["a fragment that two classes read by it",
            SHELVES.replace("StrictShelf right", "Shelf right"), "Shelves",
            "{ left: shelf { ...F } right: shelf { ...F } } fragment F on Shelf { item { id } }",
            "{ left: shelf { ...F } right: shelf { ...F } } fragment F on Shelf { item { __typename id } }"],
        ["a fragment in a fragment that another class reads without it, under conditions",
            SHELVES, "Shelves",
            "query (\$a: Boolean!) { right: shelf { ...F } left: shelf { ... # c\r\n,F @include(if: \$a) } }\nfragment F on Shelf { ...F_2 }\n# the item\nfragment F_2 on Shelf { item @skip(if: \$a) { id } }\n",
            "query (\$a: Boolean!) { right: shelf { ...F } left: shelf { ... # c\r\n,F_3 @include(if: \$a) } }\nfragment F on Shelf { ...F_2 }\n# the item\nfragment F_2 on Shelf { item @skip(if: \$a) { id } }\n"
                + "\nfragment F_2_2 on Shelf { item @skip(if: \$a) { __typename id } }\nfragment F_3 on Shelf { ...F_2_2 }\n# the item"],
        ["a deferred fragment with a label, of a fragment that another class reads without it",
            SHELVES, "io.micronaut.graphql.client.GraphQLResponse<Shelves>",
            '{ left: shelf { ...F } right: shelf { ...F } } fragment F on Shelf { ... @defer(label: "x") { item { id } } }',
            '{ left: shelf { ...F_2 } right: shelf { ...F } } fragment F on Shelf { ... @defer(label: "x") { item { id } } }\nfragment F_2 on Shelf { ... @defer(label: "F_2:x") { item { __typename id } } }'],
        ["labels of a fragment that three classes read in three ways",
            SHELF + """
                @JsonIgnoreProperties(ignoreUnknown = false) @Serdeable record Strict(String id) {}
                @Serdeable record Plain(@Nullable Strict a, @Nullable Strict b) {}
                @Serdeable record ByA(@Nullable Named a, @Nullable Strict b) {}
                @Serdeable record ByB(@Nullable Strict a, @Nullable Named b) {}
                @Serdeable record Shelves(@Nullable ByA left, @Nullable Plain middle, @Nullable ByB right) {}
                """, "io.micronaut.graphql.client.GraphQLResponse<Shelves>",
            '{ left: shelf { ...F } middle: shelf { ...F } right: shelf { ...F } } fragment F on Shelf { a: item { id } ...G @defer(label: """x""") items @stream(label: "s") { id } } fragment G on Shelf { b: item { id } }',
            '{ left: shelf { ...F_2 } middle: shelf { ...F } right: shelf { ...F_3 } } fragment F on Shelf { a: item { id } ...G @defer(label: """x""") items @stream(label: "s") { id } } fragment G on Shelf { b: item { id } }'
                + '\nfragment G_2 on Shelf { b: item { __typename id } }'
                + '\nfragment F_2 on Shelf { a: item { __typename id } ...G @defer(label: """F_2:x""") items @stream(label: "F_2:s") { id } }'
                + '\nfragment F_3 on Shelf { a: item { id } ...G_2 @defer(label: """F_3:x""") items @stream(label: "F_3:s") { id } }'],
        ["a field that only one subtype reads by it",
            INFO + """
                @JsonSubTypes({@JsonSubTypes.Type(value = RB.class, name = "Book"), @JsonSubTypes.Type(value = RF.class, name = "Film")})
                @Serdeable sealed interface Named permits RB, RF {}
                @Serdeable record RB(java.util.@Nullable List<Named> related) implements Named {}
                @JsonIgnoreProperties(ignoreUnknown = false) @Serdeable record Strict(@Nullable String id) {}
                @Serdeable record RF(java.util.@Nullable List<Strict> related) implements Named {}
                """, LIST,
            "{ things { ... on Book { related { ... on Book { id } } } ... on Film { related { ... on Book { id } } } } }",
            "{ things { __typename ... on Book { related { __typename ... on Book { id } } } ... on Film { related { ... on Book { id } } } } }"],
        ["a field that one subtype reads by it, where the operation selects it for that subtype",
            NAMED.replace("@Nullable String title", "@Nullable Named near").replace("@Nullable Integer minutes", "@Nullable Strict near")
                + "@JsonIgnoreProperties(ignoreUnknown = false) @Serdeable record Strict(String id) {}", "Named",
            "{ node { id near { id } ... on Book { near { __typename } } } }",
            "{ node { __typename id near { id } ... on Book { near { __typename } } } }"],
        ["the values of a map whose property says how they are read",
            NAMED.replace(INFO, "") + "@Serdeable record Data(" + INFO + "java.util.@Nullable Map<String, Named> shelf, @Nullable F other) {}", "Data",
            "{ shelf { item { id } } other: node { id ... on Film { minutes } } }",
            "{ shelf { item { __typename id } } other: node { id ... on Film { minutes } } }"],
        ["a class that has the type name as a property",
            """@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "__typename", visible = true)
                @Serdeable class Named { private final String type; private final String id;
                    @JsonCreator Named(@JsonProperty("__typename") String type, @JsonProperty("id") String id) { this.type = type; this.id = id; }
                    @JsonProperty("__typename") public String getType() { return type; } public String getId() { return id; } }""", "Named",
            "{ node { id } }",
            "{ node { __typename id } }"],
        ["the type of subscriptions as the result of a query",
            INFO + """@JsonSubTypes(@JsonSubTypes.Type(value = Changed.class, name = "Subscription")) @Serdeable interface Events {}
                @Serdeable record Changed(@Nullable Plain changed) implements Events {}
                @Serdeable record Plain(String id) {}""", "Events",
            "{ events { changed { id } } }",
            "{ events { __typename changed { id } } }"]
    ]

    @TempDir
    Path clientDir

    JavaParser lastParser

    void setup() {
        Files.writeString(clientDir.resolve("schema.graphqls"), SCHEMA)
    }

    @Unroll
    void "__typename is added where the result is read by it: #description"() {
        when:
        def operation = compile(types, returnType, document)

        then:
        operation.stringValue(PREPARED, "document").get() == sent
        operation.stringValue(PREPARED, "sha256").get() == sha256(sent)
        // GraphQL Java checks this only in some versions, not in the one that validates the document here
        labels(operation.stringValue(PREPARED, "document").get()).countBy { it }.every { it.value == 1 }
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
        def operation = compile(types, returnType, document)

        then:
        operation.stringValue(PREPARED, "document").get() == document
        operation.stringValue(PREPARED, "sha256").get() == sha256(document)

        where:
        description           | returnType | types   | document
        "already selected"    | "Named"    | SEALED  | "# c\r\n{  node{ __typename,id }  }\n\n"
        "from a fragment"     | "Named"    | SEALED  | "{ node { ...N } } fragment N on Node { __typename id }"
        "another property"    | "Named"    | SEALED.replace('property = "__typename"', 'property = "id"') | "{ node { __typename: id } }"
        "no @JsonTypeInfo"    | "Named"    | '@Serdeable interface Named {}' | "{ node { id } }"
        "a deduced subtype"   | "Named"    | '@JsonTypeInfo(use = JsonTypeInfo.Id.DEDUCTION) @Serdeable sealed interface Named permits X {} @Serdeable record X(String id) implements Named {}' | "{ node { id } }"
        "a concrete class"    | "Named"    | '@Serdeable record Named(String id) {}' | "{ node { id } }"
        "a key from another field" | "Named" | SEALED | "{ node { __typename: id } }"
        "a key from another field on each type" | "Named" | SEALED | "{ thing { ... on Book { __typename: id } ... on Film { __typename: id } } }"
        "in the fragments on each type" | "Named" | SEALED | "{ thing { ... on Book { __typename id } ... on Film { __typename id } } }"
        "a concrete subtype, which Micronaut Serialization reads without it" | "SB" | SEALED | "{ book { id } }"
        "a final class with its own @JsonTypeInfo, which Micronaut Serialization reads without it" | "Named" | INFO + '@Serdeable record Named(String id) {}' | "{ node { id } }"
        "a property with @JsonTypeInfo of a final class" | "Shelf" | '@Serdeable record Named(String id) {} @Serdeable record Shelf(' + INFO + '@Nullable Named item) {}' | "{ shelf { item { id } } }"
        "a map with @JsonTypeInfo of a final class" | "Data" | STRICT_MAP.replace("class Strict", "final class Strict") | "{ shelf { item { id } } node { id } }"
        "a map without @JsonTypeInfo of a strict class" | "Data" | STRICT_MAP.replace(INFO, "") | "{ shelf { item { id } } node { id } }"
        "a property of a concrete subtype" | "Shelf" | SEALED + '@Serdeable record Shelf(@Nullable SB item) {}' | "{ shelf { item { id } } }"
        "a type name beside the property" | "Shelf" | NAMED.replace(INFO, "") + '@Serdeable record Shelf(' + INFO.replace('property', 'include = JsonTypeInfo.As.EXTERNAL_PROPERTY, property') + '@Nullable Named item) {}' | "{ shelf { item { id } } }"
        "a wrapper object" | "Named" | SEALED.replace('property = "__typename"', 'property = "__typename", include = JsonTypeInfo.As.WRAPPER_OBJECT') | "{ node { id } }"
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
            "query (\$a: Boolean!) { node { __typename: id @include(if: \$a) } }",
            "{ node { ... on Book { __typename: id } } }",
            "query (\$a: Boolean!) { node { ...N @include(if: \$a) } } fragment N on Node { __typename: id }"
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

    void "a subtype named for no object type of the schema compiles without a warning"() {
        when:
        build(INFO + '''
            @Serdeable sealed interface Named permits SB, SM {}
            @Serdeable @JsonTypeName("Book") record SB(String id) implements Named {}
            @Serdeable record SM(String id) implements Named {}
            ''', '@GraphQLOperation("{ book { __typename id } }") @Nullable Named book();')

        then:
        warnings() == []
    }

    void "a concrete sealed class of Java is checked as any class"() {
        when:
        build('''
            @Serdeable sealed class Named permits Sub {
                private String title;
                public @Nullable String getTitle() { return title; }
                public void setTitle(@Nullable String title) { this.title = title; }
            }
            @Serdeable final class Sub extends Named {}
            ''', '@GraphQLOperation("{ node { id } }") @Nullable Named named();')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("The property title of test.Named is not selected")
    }

    void "__typename is added to what a property holds that the naming strategy of its class names: #strategy"() {
        when:
        def document = build(NAMED + """
            @Serdeable(naming = io.micronaut.serde.config.naming.${strategy}.class) record Shelf(@Nullable Named topItem) {}
            """, "@GraphQLOperation(\"{ shelf { $key: item { id } } }\") @Nullable Shelf named();")
            .getRequiredMethod("named").stringValue(PREPARED, "document").get()

        then:
        document == "{ shelf { $key: item { __typename id } } }"

        where:
        strategy            | key
        "SnakeCaseStrategy" | "top_item"
        "IdentityStrategy"  | "topItem"
    }

    void "a subtype whose naming strategy is not known compiles without a warning, and nothing is added to what it holds"() {
        when:
        def document = build(INFO + """
            @Serdeable sealed interface Named permits SB, SF {}
            @Serdeable(naming = Prefixed.class) @JsonTypeName("Book") record SB(String id, java.util.@Nullable List<Named> related) implements Named {}
            @Serdeable @JsonTypeName("Film") record SF(String id) implements Named {}
            class Prefixed implements io.micronaut.serde.config.naming.PropertyNamingStrategy {
                @Override public String translate(io.micronaut.core.annotation.AnnotatedElement element) { return "x_" + element.getName(); }
            }
            """, '@GraphQLOperation("{ things { ... on Book { x_id: id x_related: related { ... on Film { id } } } } }") java.util.List<Named> named();')
            .getRequiredMethod("named").stringValue(PREPARED, "document").get()

        then:
        document == "{ things { __typename ... on Book { x_id: id x_related: related { ... on Film { id } } } } }"
        warnings() == []
    }

    void "nothing is added without a schema"() {
        when:
        def operation = buildBeanDefinition('test.PolyClient$Intercepted', source(SEALED, '@GraphQLOperation("{ node { id } }") @Nullable Named named();')
            .replace('"https://example.com"', 'value = "https://example.com", schema = ""')).getRequiredMethod("named")

        then:
        operation.stringValue(PREPARED, "document").get() == "{ node { id } }"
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
        String nullable = returnType.contains(".") ? "" : "@Nullable "
        String parameters = document.contains('$a') ? "boolean a" : ""
        "@GraphQLOperation(documentName = \"op\"$operationName) $nullable$returnType named($parameters);"
    }

    private static List<String> labels(String document) {
        (document =~ /label: "+([^"]+)"/).collect { it[1] }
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
