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
package io.micronaut.graphql

import graphql.Scalars
import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.DataFetcherFactoryEnvironment
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLSchema
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.env.Environment
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.graphql.annotation.GraphQLIgnore
import io.micronaut.graphql.annotation.GraphQLName
import io.micronaut.http.annotation.Get
import io.micronaut.http.annotation.QueryValue
import io.micronaut.http.client.annotation.Client
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import org.eclipse.microprofile.graphql.Name
import spock.lang.AutoCleanup
import spock.lang.Specification

class GraphQLIntrospectionPropertyDataFetcherSpec extends Specification {

    @AutoCleanup
    EmbeddedServer embeddedServer

    GraphQLClient graphQLClient
    GraphQL graphQL

    def setup() {
        embeddedServer = ApplicationContext.run(
                EmbeddedServer,
                ["spec.name": GraphQLIntrospectionPropertyDataFetcherSpec.simpleName],
                Environment.TEST)
        graphQLClient = embeddedServer.applicationContext.getBean(GraphQLClient)
        graphQL = embeddedServer.applicationContext.getBean(GraphQL)
    }

    void "introspected fields are resolved without reflection metadata"() {
        when:
        GraphQLResponseBody response = graphQLClient.book("query { book { name } }")
        def bookType = graphQL.graphQLSchema.getObjectType("Book")
        def nameField = bookType.getFieldDefinition("name")

        then:
        response.getSpecification()["data"]["book"]["name"] == "Micronaut GraphQL"
        graphQL.graphQLSchema.codeRegistry.getDataFetcher(bookType, nameField) instanceof MicronautBeanPropertyDataFetcher
    }

    void "null introspected fields do not fall back to reflection"() {
        when:
        GraphQLResponseBody response = graphQLClient.book("query { nullBook { name } }")
        def bookType = graphQL.graphQLSchema.getObjectType("Book")
        def nameField = bookType.getFieldDefinition("name")

        then:
        response.getSpecification()["data"]["nullBook"]["name"] == null
        graphQL.graphQLSchema.codeRegistry.getDataFetcher(bookType, nameField) instanceof MicronautBeanPropertyDataFetcher
    }

    void "null sources return null"() {
        given:
        def dataFetcher = dataFetcher()

        expect:
        dataFetcher.get(fieldDefinition("name"), null, { null }) == null
    }

    void "map sources preserve null values and missing keys return null"() {
        given:
        def dataFetcher = dataFetcher()

        expect:
        dataFetcher.get(fieldDefinition("name"), [name: null], { null }) == null
        dataFetcher.get(fieldDefinition("name"), [:], { null }) == null
    }

    void "data fetching environment overload falls back to reflective property lookup"() {
        given:
        def dataFetcher = dataFetcher()
        def environment = Stub(DataFetchingEnvironment) {
            getFieldDefinition() >> fieldDefinition("name")
            getSource() >> new LegacyBook("Micronaut GraphQL")
        }

        expect:
        dataFetcher.get(environment) == "Micronaut GraphQL"
    }

    void "missing introspected properties return null"() {
        given:
        def dataFetcher = dataFetcher()

        expect:
        dataFetcher.get(fieldDefinition("name"), new TitleOnlyBook("Micronaut GraphQL"), { null }) == null
    }

    void "a field named by the GraphQL name of a constructor argument reads the property of the same name"() {
        given:
        def dataFetcher = dataFetcher()
        def book = new ConstructorNamedBook("Micronaut GraphQL", "Graeme")

        expect:
        dataFetcher.get(fieldDefinition("name"), book, { null }) == "Micronaut GraphQL"
        dataFetcher.get(fieldDefinition("author"), book, { null }) == "Graeme"
    }

    void "a write-only or ignored property does not take the name of a readable one"() {
        given:
        def dataFetcher = dataFetcher()
        def book = new ShadowedBook("Micronaut GraphQL")

        expect:
        dataFetcher.get(fieldDefinition("name"), book, { null }) == "Micronaut GraphQL"
    }

    void "an empty GraphQL name on a property keeps its name, whatever its constructor argument says"() {
        given:
        def dataFetcher = dataFetcher()
        def book = new EmptyNamedBook("Micronaut GraphQL")

        expect:
        dataFetcher.get(fieldDefinition("title"), book, { null }) == "Micronaut GraphQL"
        dataFetcher.get(fieldDefinition("alias"), book, { null }) == null
    }

    void "a property named by the @Name of MicroProfile GraphQL, compiled without its mappers, is found by the GraphQL name of its introspection"() {
        given:
        def dataFetcher = dataFetcher()

        expect: "the introspection keeps @Name, which no mapper made a GraphQL name"
        def property = BeanIntrospection.getIntrospection(Paint).getRequiredProperty("color", String)
        property.stringValue("org.eclipse.microprofile.graphql.Name").get() == "shade"
        !property.hasAnnotation(GraphQLName)

        and: "the default data fetcher does not guess other names"
        dataFetcher.get(fieldDefinition("color"), new Paint(), { null }) == "Brown"
        dataFetcher.get(fieldDefinition("shade"), new Paint(), { null }) == null
    }

    void "a field that the index binds to a property of its class is read from it by its Java name, whatever the name of the field"() {
        given:
        def dataFetcher = boundDataFetcher([
                (SwappedPaint.name): [right: "left", left: "right"],
                (Paint.name)       : [shade: "color"],
                (FieldPaint.name)  : [shade: "color"],
                (Colored.name)     : [hue: "color"]])

        expect: "fields named by the names of each other's properties"
        dataFetcher.get(fieldDefinition("right"), new SwappedPaint(), { null }) == "left value"
        dataFetcher.get(fieldDefinition("left"), new SwappedPaint(), { null }) == "right value"

        and: "a field named by @Name, which the introspection does not know"
        dataFetcher.get(fieldDefinition("shade"), new Paint(), { null }) == "Brown"

        and: "the introspection reads the property, not reflection"
        dataFetcher.get(fieldDefinition("shade"), new FieldPaint("Brown"), { null }) == "Brown"

        and: "a subclass without an introspection of its own, through the introspection of the class of the index"
        dataFetcher.get(fieldDefinition("shade"), new DerivedPaint(), { null }) == "Brown"

        and: "a class whose interface is in the index"
        dataFetcher.get(fieldDefinition("hue"), new ColoredPaint(), { null }) == "Teal"

        and: "a field or a class that the index does not have is read as the introspection names it"
        dataFetcher.get(fieldDefinition("color"), new Paint(), { null }) == "Brown"
        dataFetcher.get(fieldDefinition("name"), new Book("Micronaut GraphQL"), { null }) == "Micronaut GraphQL"
        dataFetcher.get(fieldDefinition("shade"), [shade: "Map"], { null }) == "Map"
    }

    void "a subclass reads each field from the property that the nearest class of the index binding that field binds it to"() {
        given: "the index binds shade in Paint, and only finish in DetailedPaint"
        def dataFetcher = boundDataFetcher([
                (Paint.name)          : [shade: "color"],
                (DetailedPaint.name)  : [finish: "finish"],
                (RestrictedPaint.name): [finish: "finish"]])

        expect:
        dataFetcher.get(fieldDefinition("shade"), new DetailedPaint(), { null }) == "Brown"
        dataFetcher.get(fieldDefinition("finish"), new DetailedPaint(), { null }) == "Matte"

        and: "through the introspection of the class of the index, for a property that the subclass's leaves out"
        dataFetcher.get(fieldDefinition("shade"), new RestrictedPaint(), { null }) == "Brown"
        dataFetcher.get(fieldDefinition("finish"), new RestrictedPaint(), { null }) == "Matte"
    }

    void "a field that the index binds to a property that the introspection ignores reads nothing, rather than the property"() {
        given: "the index of a processor that did not see why the introspection of a model compiled in another module ignores secret"
        def dataFetcher = boundDataFetcher([(IgnoringPaint.name): [secret: "secret", hidden: "secret", shade: "color"]])

        expect: "the ignored property is read neither by its name nor through another field the index binds to it"
        dataFetcher.get(fieldDefinition("secret"), new IgnoringPaint(), { null }) == null
        dataFetcher.get(fieldDefinition("hidden"), new IgnoringPaint(), { null }) == null

        and: "nor through the introspection of the class of the index, for a subclass without one of its own"
        dataFetcher.get(fieldDefinition("secret"), new DerivedIgnoringPaint(), { null }) == null
        dataFetcher.get(fieldDefinition("hidden"), new DerivedIgnoringPaint(), { null }) == null

        and: "the other fields of the index are read"
        dataFetcher.get(fieldDefinition("shade"), new IgnoringPaint(), { null }) == "Brown"
    }

    void "a field that the index binds by the Java name of a property that the introspection renames is read from it"() {
        given: "the index of a processor that did not see the GraphQL name that the introspection of a model compiled in another module gives color"
        def dataFetcher = boundDataFetcher([(RenamedPaint.name): [color: "color"]])

        expect:
        dataFetcher.get(fieldDefinition("color"), new RenamedPaint(), { null }) == "Green"
        dataFetcher.get(fieldDefinition("tint"), new RenamedPaint(), { null }) == "Green"
    }

    void "a property never takes the GraphQL name of another property"() {
        given:
        def dataFetcher = dataFetcher()
        def paint = new ShadingPaint()

        expect:
        dataFetcher.get(fieldDefinition("shade"), paint, { null }) == "shade"
        dataFetcher.get(fieldDefinition("color"), paint, { null }) == "color"
        dataFetcher.get(fieldDefinition("tint"), paint, { null }) == "hue"
        dataFetcher.get(fieldDefinition("hue"), paint, { null }) == "tone"
    }

    void "ignored and renamed introspected properties do not fall back to reflection"() {
        given:
        def dataFetcher = dataFetcher()

        expect:
        dataFetcher.get(fieldDefinition("secret"), new SecureBook("secret-value", "Renamed"), { null }) == null
        dataFetcher.get(fieldDefinition("title"), new SecureBook("secret-value", "Renamed"), { null }) == null
        dataFetcher.get(fieldDefinition("displayTitle"), new SecureBook("secret-value", "Renamed"), { null }) == "Renamed"
    }

    void "a field resolves to the property renamed to it, though another property has the field's Java name"() {
        given:
        def dataFetcher = dataFetcher()
        def book = new RetitledBook("Dune", "Dune (Ace edition)")

        expect:
        dataFetcher.get(fieldDefinition("title"), book, { null }) == "Dune (Ace edition)"
        dataFetcher.get(fieldDefinition("originalTitle"), book, { null }) == "Dune"
        dataFetcher.get(fieldDefinition("label"), book, { null }) == null
    }

    void "a property named for a field reads it, though a plain property of that name comes first or last: #source.class.simpleName"() {
        expect:
        dataFetcher().get(fieldDefinition("title"), source, { null }) == "Dune (displayed)"

        where:
        source << [new PlainTitleFirstBook(), new PlainTitleLastBook()]
    }

    void "an ignored or write-only property renamed to a field does not hide the readable property of the field's name"() {
        given:
        def dataFetcher = dataFetcher()
        def book = new AliasedBook("Dune", "DUNE-1965")

        expect:
        dataFetcher.get(fieldDefinition("title"), book, { null }) == "Dune"
        dataFetcher.get(fieldDefinition("legacyTitle"), book, { null }) == null
    }

    void "a field that only an ignored property is renamed to does not fall back to reflection"() {
        given:
        def dataFetcher = dataFetcher()

        expect: "the public field of the same name is not read"
        dataFetcher.get(fieldDefinition("code"), new CodedBook("internal"), { null }) == null
    }

    void "self-renamed introspected property still resolves"() {
        given:
        def dataFetcher = dataFetcher()

        expect:
        dataFetcher.get(fieldDefinition("name"), new SelfNamedBook("Micronaut"), { null }) == "Micronaut"
    }

    private static GraphQLFieldDefinition fieldDefinition(String name) {
        GraphQLFieldDefinition.newFieldDefinition()
                .name(name)
                .type(Scalars.GraphQLString)
                .build()
    }

    private static MicronautBeanPropertyDataFetcher<Object> boundDataFetcher(Map<String, Map<String, String>> properties) {
        (MicronautBeanPropertyDataFetcher<Object>) MicronautBeanPropertyDataFetcher.factory(properties, null)
                .get((DataFetcherFactoryEnvironment) null)
    }

    private static MicronautBeanPropertyDataFetcher<Object> dataFetcher() {
        (MicronautBeanPropertyDataFetcher<Object>) MicronautBeanPropertyDataFetcher.factory(null)
                .get((DataFetcherFactoryEnvironment) null)
    }

    @Client("/graphql")
    static interface GraphQLClient {

        @Get("{?query}")
        GraphQLResponseBody book(@QueryValue String query)
    }

    @Factory
    static class GraphQLFactory {

        @Bean
        @Singleton
        @Requires(property = "spec.name", value = "GraphQLIntrospectionPropertyDataFetcherSpec")
        GraphQL graphQL(BookDataFetcher bookDataFetcher) {
            TypeDefinitionRegistry typeRegistry = new SchemaParser().parse("""
                type Query {
                    book: Book
                    nullBook: Book
                }

                type Book {
                    name: String
                }
            """)

            RuntimeWiring runtimeWiring = RuntimeWiring.newRuntimeWiring()
                    .type("Query", typeWiring -> typeWiring
                            .dataFetcher("book", bookDataFetcher)
                            .dataFetcher("nullBook", bookDataFetcher))
                    .build()

            GraphQLSchema graphQLSchema = new SchemaGenerator().makeExecutableSchema(typeRegistry, runtimeWiring)
            return GraphQL.newGraphQL(graphQLSchema).build()
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "GraphQLIntrospectionPropertyDataFetcherSpec")
    static class BookDataFetcher implements DataFetcher<Book> {

        @Override
        Book get(graphql.schema.DataFetchingEnvironment environment) {
            return environment.field.name == "nullBook" ? new Book(null) : new Book("Micronaut GraphQL")
        }
    }

    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class Book {
        private final String name

        Book(String name) {
            this.name = name
        }
    }

    static class LegacyBook {
        private final String name

        LegacyBook(String name) {
            this.name = name
        }

        String getName() {
            return name
        }
    }

    /**
     * Shaped as kapt compiles a Kotlin data class: the annotation is on the constructor argument only.
     */
    @Introspected
    static class ConstructorNamedBook {
        private final String title
        private final String author

        ConstructorNamedBook(@GraphQLName("name") String title, String author) {
            this.title = title
            this.author = author
        }

        String getTitle() {
            return title
        }

        String getAuthor() {
            return author
        }
    }

    /**
     * A write-only property and an ignored one, both named {@code name}, beside a readable {@code name}.
     */
    @Introspected
    static class ShadowedBook {
        private final String name

        ShadowedBook(String name) {
            this.name = name
        }

        @GraphQLName("name")
        void setAlias(String alias) {
        }

        @GraphQLName("name")
        @GraphQLIgnore
        String getHidden() {
            return "hidden"
        }

        String getName() {
            return name
        }
    }

    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class EmptyNamedBook {
        @GraphQLName("")
        public final String title

        EmptyNamedBook(@GraphQLName("alias") String title) {
            this.title = title
        }

        /**
         * What the reflective fallback would read, so that the test sees the introspection read the field.
         */
        String getTitle() {
            return "read by reflection"
        }
    }

    /**
     * Compiled without the mappers of Micronaut GraphQL for MicroProfile, as a dependency may be.
     */
    @Introspected
    static class Paint {
        @Name("shade")
        String getColor() {
            return "Brown"
        }
    }

    /**
     * Compiled with the mappers that made the @Ignore of MicroProfile GraphQL a @GraphQLIgnore.
     */
    @Introspected
    static class IgnoringPaint extends Paint {
        @GraphQLIgnore
        String getSecret() {
            return "the secret"
        }
    }

    /**
     * Without an introspection of its own.
     */
    static class DerivedIgnoringPaint extends IgnoringPaint {
    }

    /**
     * Compiled with the mappers that made the @Name of MicroProfile GraphQL a @GraphQLName.
     */
    @Introspected
    static class RenamedPaint {
        @GraphQLName("tint")
        String getColor() {
            return "Green"
        }
    }

    @Introspected
    static class SwappedPaint {
        String getLeft() {
            return "left value"
        }

        String getRight() {
            return "right value"
        }
    }

    /**
     * Without an introspection of its own.
     */
    static class DerivedPaint extends Paint {
    }

    @Introspected
    static class DetailedPaint extends Paint {
        String getFinish() {
            return "Matte"
        }
    }

    @Introspected(includes = "finish")
    static class RestrictedPaint extends Paint {
        String getFinish() {
            return "Matte"
        }
    }

    static interface Colored {
        String getColor()
    }

    @Introspected
    static class ColoredPaint implements Colored {
        @Override
        String getColor() {
            return "Teal"
        }
    }

    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class FieldPaint {
        @Name("shade")
        public final String color

        FieldPaint(String color) {
            this.color = color
        }

        /**
         * What the reflective fallback would read, so that the test sees the introspection read the field.
         */
        String getColor() {
            return "read by reflection"
        }
    }

    /**
     * Properties whose @Name and Java names are the GraphQL names of others.
     */
    @Introspected
    static class ShadingPaint {
        String getShade() {
            return "shade"
        }

        @Name("shade")
        String getColor() {
            return "color"
        }

        @GraphQLName("tint")
        String getHue() {
            return "hue"
        }

        @GraphQLName("hue")
        String getTone() {
            return "tone"
        }
    }

    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class TitleOnlyBook {
        private final String title

        TitleOnlyBook(String title) {
            this.title = title
        }
    }

    @Introspected
    static class SecureBook {
        private final String secret
        private final String title

        SecureBook(String secret, String title) {
            this.secret = secret
            this.title = title
        }

        @GraphQLIgnore
        String getSecret() {
            return secret
        }

        @GraphQLName("displayTitle")
        String getTitle() {
            return title
        }
    }

    @Introspected
    static class RetitledBook {
        private final String title
        private final String label

        RetitledBook(String title, String label) {
            this.title = title
            this.label = label
        }

        @GraphQLName("originalTitle")
        String getTitle() {
            return title
        }

        @GraphQLName("title")
        String getLabel() {
            return label
        }
    }

    @Introspected
    static class PlainTitleFirstBook {
        String getTitle() {
            return "Dune"
        }

        @GraphQLName("title")
        String getDisplayTitle() {
            return "Dune (displayed)"
        }
    }

    @Introspected
    static class PlainTitleLastBook {
        @GraphQLName("title")
        String getDisplayTitle() {
            return "Dune (displayed)"
        }

        String getTitle() {
            return "Dune"
        }
    }

    @Introspected
    static class AliasedBook {
        private final String title
        private final String legacyTitle

        AliasedBook(String title, String legacyTitle) {
            this.title = title
            this.legacyTitle = legacyTitle
        }

        String getTitle() {
            return title
        }

        @GraphQLIgnore
        @GraphQLName("title")
        String getLegacyTitle() {
            return legacyTitle
        }

        @GraphQLName("title")
        void setDraftTitle(String draftTitle) {
        }
    }

    @Introspected
    static class CodedBook {
        public String code = "leaked"
        private final String internalCode

        CodedBook(String internalCode) {
            this.internalCode = internalCode
        }

        @GraphQLIgnore
        @GraphQLName("code")
        String getInternalCode() {
            return internalCode
        }
    }

    @Introspected
    static class SelfNamedBook {
        private final String name

        SelfNamedBook(String name) {
            this.name = name
        }

        @GraphQLName("name")
        String getName() {
            return name
        }
    }
}
