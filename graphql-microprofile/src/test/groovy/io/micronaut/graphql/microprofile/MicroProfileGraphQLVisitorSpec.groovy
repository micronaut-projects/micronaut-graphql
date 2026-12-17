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
package io.micronaut.graphql.microprofile

import io.micronaut.graphql.annotation.Argument
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.inject.BeanDefinition

import java.nio.file.Files

class MicroProfileGraphQLVisitorSpec extends CompilingSpec {

    void "the annotations of MicroProfile GraphQL are mapped onto those of Micronaut GraphQL"() {
        when:
        BeanDefinition<?> definition = build('''
            @Query
            public String getGreeting(@DefaultValue("Hi") String greeting) { return greeting; }

            @Query("named")
            public String other() { return ""; }

            public int length(@Source Book book) { return 0; }

            public java.util.List<String> titles(@Source java.util.List<Book> books) { return null; }

            @Query
            public boolean isReady() { return true; }

            @Query
            public String isStatus() { return ""; }

            @Query
            public Boolean isAvailable() { return Boolean.TRUE; }

            @Mutation
            public String setStatus(String status) { return status; }

            @Query
            public String getLocation(@Source Book book) { return ""; }

            @Query
            public java.util.List<String> getNames(@Source java.util.List<Book> books) { return null; }

            @Query
            public String setCount() { return ""; }

            @Mutation
            public String getToken() { return ""; }
            ''')

        then:
        definition.hasStereotype(GraphQLApi)
        method(definition, "getGreeting").stringValue(Query).get() == "greeting"
        method(definition, "getGreeting").arguments[0].annotationMetadata.stringValue(Argument, "defaultValue").get() == '"Hi"'
        method(definition, "other").stringValue(Query).get() == "named"
        method(definition, "length").stringValue(Field).get() == "length"
        !method(definition, "length").hasAnnotation(Batched)
        method(definition, "titles").hasAnnotation(Batched)
        method(definition, "isReady").stringValue(Query).get() == "ready"
        method(definition, "isStatus").stringValue(Query).get() == "isStatus"
        method(definition, "isAvailable").stringValue(Query).get() == "available"
        method(definition, "setStatus").stringValue(Mutation).get() == "status"

        and: "a query with a source is both a root field and a field of the source's type"
        method(definition, "getLocation").stringValue(Query).get() == "location"
        method(definition, "getLocation").stringValue(Field).get() == "location"

        and: "with a list of sources, the field of the source's type is batched, and the root field takes the list"
        method(definition, "getNames").stringValue(Query).get() == "names"
        method(definition, "getNames").stringValue(Field).get() == "names"
        method(definition, "getNames").hasAnnotation(Batched)

        and: "a query is named as a getter is, and a mutation as a setter is"
        method(definition, "setCount").stringValue(Query).get() == "setCount"
        method(definition, "getToken").stringValue(Mutation).get() == "getToken"
    }

    void "a model class is named for output and input apart, and @Name and @Ignore apply where they are placed"() {
        given: "no schema files, so the schema is generated"

        when:
        String sdl = buildAndReadResourceAsString(GENERATED, '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            @Type("Sketch")
            class Draft {
                @Ignore
                private String hidden;
                private String note;
                private String owner;
                public String getHidden() { return hidden; }
                public void setHidden(String hidden) { this.hidden = hidden; }
                @Ignore
                public String getNote() { return note; }
                public void setNote(String note) { this.note = note; }
                public String getOwner() { return owner; }
                @Ignore
                public void setOwner(String owner) { this.owner = owner; }
                private String label;
                @Name("caption")
                public String getLabel() { return label; }
                public void setLabel(String label) { this.label = label; }
                private String code;
                public String getCode() { return code; }
                @Name("codeIn")
                public void setCode(String code) { this.code = code; }
                @Name("tagged")
                private String tag;
                @Name("tagOut")
                public String getTag() { return tag; }
                public void setTag(String tag) { this.tag = tag; }
            }

            @GraphQLApi
            class Api {
                @Mutation
                public Draft save(Draft draft) { return draft; }

                @Mutation
                public String getStatus(@Source Draft draft) { return ""; }

                @Query
                public String version() { return ""; }
            }
            ''')

        then:
        sdl.contains("save(draft: DraftInput): Sketch")
        sdl.contains("type Sketch {\n  owner: String\n  caption: String\n  code: String\n  tagOut: String\n  status: String\n}")
        sdl.contains("input DraftInput {\n  note: String\n  label: String\n  codeIn: String\n  tagged: String\n}")

        and: "a mutation with a source is named as a setter is, and its field of the source's type as a getter is"
        sdl.contains("getStatus(draft: DraftInput): String")
    }

    void "@Description of MicroProfile GraphQL takes precedence over the Javadoc, which describes what it does not"() {
        when:
        String sdl = buildAndReadResourceAsString(GENERATED, '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            /** Javadoc of the genre. */
            @Description("Described genre")
            enum Genre {
                /** Javadoc of fiction. */
                @Description("Described fiction")
                FICTION,
                /** Stories of the past. */
                HISTORY
            }

            /**
             * A published book.
             */
            @io.micronaut.core.annotation.Introspected
            class Book {
                /** Javadoc of the title. */
                @Description("Described title")
                private String title;
                /** The genre of the book. */
                private Genre genre;
                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
                public Genre getGenre() { return genre; }
                public void setGenre(Genre genre) { this.genre = genre; }
            }

            @GraphQLApi
            class Api {
                /**
                 * Javadoc of book.
                 *
                 * @param title javadoc of the title
                 */
                @Query
                @Description("Described book")
                public Book book(@Description("Described title argument") String title) { return null; }

                /**
                 * Lists the books.
                 *
                 * @param genre the genre of the books
                 */
                @Query
                public java.util.List<Book> books(Genre genre) { return null; }
            }
            ''')

        then:
        !sdl.toLowerCase().contains("javadoc")
        sdl.contains('  """Described book"""\n  book("Described title argument" title: String): Book\n')
        sdl.contains('  """Lists the books."""\n  books("the genre of the books" genre: Genre): [Book]\n')
        sdl.contains('"""A published book."""\ntype Book {\n  """Described title"""\n  title: String\n  """The genre of the book."""\n  genre: Genre\n}')
        sdl.contains('"""Described genre"""\nenum Genre {\n  """Described fiction"""\n  FICTION\n  """Stories of the past."""\n  HISTORY\n}')
    }

    void "#description fails the build"() {
        when:
        build(resolvers)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                  | resolvers                                                                          | message
        "@DateFormat on a string"    | '@Query public String date(@DateFormat("yyyy") String date) { return ""; }'          | "@DateFormat of MicroProfile GraphQL formats a LocalDate, a LocalTime, a LocalDateTime, an OffsetDateTime, an OffsetTime, a ZonedDateTime or a Date, or an array, a collection or an Optional of them, not java.lang.String"
        "@NumberFormat on a string"  | '@Query @NumberFormat("#.0") public String number() { return ""; }'                  | "@NumberFormat of MicroProfile GraphQL formats a number (byte, short, int, long, float, double, BigInteger or BigDecimal, or their wrappers), or an array, a collection or an Optional of them, not java.lang.String"
        "both formats"               | '@Query @NumberFormat("#.0") @DateFormat("yyyy") public java.time.LocalDate both() { return null; }' | "@DateFormat and @NumberFormat of MicroProfile GraphQL cannot both format a value"
        "@DateFormat without a pattern" | '@Query @DateFormat(locale = "en-GB") public java.time.LocalDate day() { return null; }' | "@DateFormat of MicroProfile GraphQL needs the pattern of the date or the time"
        "malformed JSON default"     | '@Query public String books(@DefaultValue("{bad") Book book) { return ""; }'        | "@DefaultValue of MicroProfile GraphQL has invalid JSON"
        "a raw tab in a JSON string" | '@Query public String books(@DefaultValue("{\\"title\\": \\"a\tb\\"}") Book book) { return ""; }' | "unescaped control character U+0009"
        "a signed unicode escape"    | '@Query public String books(@DefaultValue("{\\"title\\": \\"\\\\u+041\\"}") Book book) { return ""; }' | "invalid unicode escape"
        "a formatted list default that is not a JSON array" | '@Query public String codes(@DefaultValue("oops") java.util.List<@NumberFormat("000") Integer> codes) { return ""; }' | "@DefaultValue of MicroProfile GraphQL is not a JSON array for the list parameter codes: oops"
        "a list default that is not a JSON array" | '@Query public String ids(@DefaultValue("1") java.util.List<Integer> ids) { return ""; }' | "@DefaultValue of MicroProfile GraphQL is not a JSON array for the list parameter ids: 1"
        "a JSON number with a leading zero" | '@Query public String codes(@DefaultValue("[007]") java.util.List<@NumberFormat("000") Integer> codes) { return ""; }' | "@DefaultValue of MicroProfile GraphQL has invalid JSON for parameter codes: invalid JSON value at position 1"
        "a null element of a primitive array" | '@Query public String rows(@DefaultValue("[[null]]") int[][] rows) { return ""; }' | "@DefaultValue of MicroProfile GraphQL has invalid JSON for parameter rows: null cannot bind to primitive type int"
        "a negative JSON number with a leading zero" | '@Query public String ids(@DefaultValue("[-01]") java.util.List<Integer> ids) { return ""; }' | "@DefaultValue of MicroProfile GraphQL has invalid JSON for parameter ids: invalid JSON value at position 1"
        "a form feed between JSON array elements" | '@Query public String ids(@DefaultValue("[1,\\f2]") java.util.List<Integer> ids) { return ""; }' | "@DefaultValue of MicroProfile GraphQL has invalid JSON for parameter ids"
        "a form feed after a JSON array" | '@Query public String ids(@DefaultValue("[1]\\f") java.util.List<Integer> ids) { return ""; }' | "@DefaultValue of MicroProfile GraphQL has invalid JSON for parameter ids"
        "a form feed before a JSON array" | '@Query public String ids(@DefaultValue("\\f[1]") java.util.List<Integer> ids) { return ""; }' | "@DefaultValue of MicroProfile GraphQL is not a JSON array for the list parameter ids"
        "a form feed before the null of an input object" | '@Query public String books(@DefaultValue("\\fnull") Book book) { return ""; }' | "@DefaultValue of MicroProfile GraphQL is not valid for parameter book"
        "a default value on a method" | '@Query @DefaultValue("1") public String one() { return ""; }'                     | "@DefaultValue of MicroProfile GraphQL is supported on the arguments of a method only"
    }

    void "broadened @DefaultValue types and @Type vs @Name precedence are supported"() {
        given:

        when:
        String sdl = buildAndReadResourceAsString(GENERATED, '''
            package test;

            import org.eclipse.microprofile.graphql.*;
            import java.time.LocalDate;
            import java.util.*;

            enum Kind { A, B }

            @io.micronaut.core.annotation.Introspected
            @Type("Primary")
            @Name("Secondary")
            class FilterInput {
                private String title;
                private Kind kind;
                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
                public Kind getKind() { return kind; }
                public void setKind(Kind kind) { this.kind = kind; }
            }

            @GraphQLApi
            class Api {
                @Query
                public FilterInput check(
                        @DefaultValue("2026-01-01") LocalDate date,
                        @DefaultValue("123e4567-e89b-12d3-a456-426614174000") UUID id,
                        @DefaultValue("7") Optional<Integer> limit,
                        @DefaultValue("[1, 2]") List<Integer> ids,
                        @DefaultValue("[\\"A\\", \\"B\\"]") List<Kind> kinds,
                        @DefaultValue("{\\"title\\": \\"Hi\\", \\"kind\\": \\"B\\"}") FilterInput filter) {
                    return filter;
                }
            }
            ''')

        then:
        sdl.contains("type Primary {")
        sdl.contains("input Secondary {")
        sdl.contains('date: Date = "2026-01-01"')
        sdl.contains('id: ID = "123e4567-e89b-12d3-a456-426614174000"')
        sdl.contains('limit: Int = 7')
        sdl.contains('ids: [Int] = [1, 2]')
        sdl.contains('kinds: [Kind] = [A, B]')
        sdl.contains('filter: Secondary = {title : "Hi", kind : B}')
    }

    void "a string default is the value itself, even one that starts as JSON does, and a JSON default may escape a control character or a unicode character"() {
        given:

        when:
        String sdl = buildAndReadResourceAsString(GENERATED, '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Book {
                private String title;
                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
            }

            @GraphQLApi
            class Api {
                @Query
                public String label(@DefaultValue("[draft]") String bracketed,
                                    @DefaultValue("{braced}") String braced,
                                    @DefaultValue("{\\"title\\": \\"a\\\\tb\\"}") Book book,
                                    @DefaultValue("{\\"title\\": \\"\\\\u0041\\"}") Book unicode) {
                    return bracketed;
                }
            }
            ''')

        then:
        sdl.contains('bracketed: String = "[draft]"')
        sdl.contains('braced: String = "{braced}"')
        sdl.contains('book: BookInput = {title : "a\\tb"}')
        sdl.contains('unicode: BookInput = {title : "A"}')
    }

    @spock.lang.Unroll
    void "#annotation on a string field of a model class fails the build"() {
        when:
        buildBeanDefinition('test.Api', '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Filter {
                ANNOTATION
                private String text;
                public String getText() { return text; }
                public void setText(String text) { this.text = text; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public String find(Filter filter) { return ""; }
            }
            '''.replace("ANNOTATION", annotation))

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        annotation                | message
        '@DefaultValue("x")'      | "@DefaultValue of MicroProfile GraphQL is supported on the arguments of a method only, not on the fields of an input type"
        '@DateFormat("yyyy")'     | "@DateFormat of MicroProfile GraphQL formats a LocalDate"
        '@NumberFormat("#.0")'    | "@NumberFormat of MicroProfile GraphQL formats a number"
    }

    private static io.micronaut.inject.ExecutableMethod<?, ?> method(BeanDefinition<?> definition, String name) {
        return definition.executableMethods.find { it.methodName == name }
    }

    private BeanDefinition<?> build(String resolvers) {
        buildBeanDefinition('test.Api', '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Book {
                private String title;
                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
            }

            @GraphQLApi
            public class Api {
            ''' + resolvers + '''
            }
            ''')
    }
}
