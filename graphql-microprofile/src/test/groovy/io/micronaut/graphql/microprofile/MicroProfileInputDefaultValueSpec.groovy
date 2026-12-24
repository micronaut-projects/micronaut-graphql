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

import graphql.language.AstPrinter
import graphql.language.FieldDefinition
import graphql.language.InputObjectTypeDefinition
import graphql.language.InputValueDefinition
import graphql.language.ObjectTypeDefinition
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.graphql.annotation.GraphQLInputDefault
import org.eclipse.microprofile.graphql.DefaultValue

import java.nio.file.Files
import java.nio.file.Path

class MicroProfileInputDefaultValueSpec extends CompilingSpec {

    static final String FILTER = '''
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            enum Size { S, M, L }

            @io.micronaut.core.annotation.Introspected
            class Tag {
                private String label;
                private int weight;
                public String getLabel() { return label; }
                public void setLabel(String label) { this.label = label; }
                public int getWeight() { return weight; }
                public void setWeight(int weight) { this.weight = weight; }
            }

            @io.micronaut.core.annotation.Introspected
            class Filter {
                @DefaultValue("5")
                private int limit;
                private Size size;
                @NonNull
                @DefaultValue("{\\"label\\": \\"new\\", \\"weight\\": 2}")
                private Tag tag;
                private List<String> words;
                private String title;

                public int getLimit() { return limit; }
                public void setLimit(int limit) { this.limit = limit; }
                public Size getSize() { return size; }
                @DefaultValue("M")
                public void setSize(Size size) { this.size = size; }
                public Tag getTag() { return tag; }
                public void setTag(Tag tag) { this.tag = tag; }
                public List<String> getWords() { return words; }
                public void setWords(@DefaultValue("[\\"a\\", \\"b\\"]") List<String> words) { this.words = words; }
                public String getTitle() { return title; }
                @NonNull
                @DefaultValue("Untitled")
                public void setTitle(String title) { this.title = title; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public Filter echo(Filter filter) { return filter; }

                @Query
                public Filter fallback(@DefaultValue("{\\"size\\": \\"L\\"}") Filter filter) { return filter; }
            }
            '''

    void "an input field with @DefaultValue on its field, its setter or the parameter of its setter has the default value, and is nullable"() {
        when:
        Path api = compile("test.Api", FILTER)
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then: "a scalar, an enum, a JSON object and a list default, and nullable input fields, even a primitive or a @NonNull one"
        inputField(registry, "FilterInput", "limit") == 'limit: Int = 5'
        inputField(registry, "FilterInput", "size") == 'size: Size = M'
        inputField(registry, "FilterInput", "tag") == 'tag: TagInput = {label : "new", weight : 2}'
        inputField(registry, "FilterInput", "words") == 'words: [String] = ["a", "b"]'
        inputField(registry, "FilterInput", "title") == 'title: String = "Untitled"'

        and: "a @NonNull on the field keeps the field of the object type non-null, and a @NonNull on the setter, which applies to the input type only, does not"
        outputField(registry, "Filter", "tag") == 'tag: Tag!'
        outputField(registry, "Filter", "title") == 'title: String'
        outputField(registry, "Filter", "limit") == 'limit: Int!'

        expect: "an omitted input field binds its default value"
        query('{ echo(filter: {}) { limit size tag { label weight } words title } }', api) ==
                [echo: [limit: 5, size: "M", tag: [label: "new", weight: 2], words: ["a", "b"], title: "Untitled"]]

        and: "an explicit null binds the default value, as for an argument with @DefaultValue"
        query('{ echo(filter: {limit: null, tag: null, title: null}) { limit tag { label } title } }', api) ==
                [echo: [limit: 5, tag: [label: "new"], title: "Untitled"]]

        and: "a value that is sent is bound"
        query('{ echo(filter: {limit: 1, size: S, tag: {label: "x", weight: 1}, words: ["c"], title: "T"}) { limit size tag { label weight } words title } }', api) ==
                [echo: [limit: 1, size: "S", tag: [label: "x", weight: 1], words: ["c"], title: "T"]]

        and: "an input object that is the default of an argument takes the defaults of the fields it leaves out"
        query('{ fallback { limit size tag { label } words title } }', api) ==
                [fallback: [limit: 5, size: "L", tag: [label: "new"], words: ["a", "b"], title: "Untitled"]]
    }

    void "a record component or a constructor parameter with @DefaultValue gives its input field the default value, which @Argument of Micronaut GraphQL does not"() {
        when:
        Path api = compile("test.Api", '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            record Page(@DefaultValue("10") int size, @DefaultValue("0") Integer offset,
                        @io.micronaut.graphql.annotation.Argument(defaultValue = "3") int depth) {
            }

            @GraphQLApi
            public class Api {
                @Query
                public String page(Page page) { return page.size() + "/" + page.offset() + "/" + page.depth(); }
            }
            ''')
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        inputField(registry, "PageInput", "size") == 'size: Int = 10'
        inputField(registry, "PageInput", "offset") == 'offset: Int = 0'

        and: "the input fields of Micronaut GraphQL's own annotations have no default value"
        inputField(registry, "PageInput", "depth") == 'depth: Int!'

        expect:
        query('{ page(page: {depth: 1}) }', api) == [page: "10/0/1"]
        query('{ page(page: {size: null, offset: 5, depth: 2}) }', api) == [page: "10/5/2"]
    }

    void "a simple default is carried by @Bindable with the value of @DefaultValue, and a JSON object or list by @GraphQLInputDefault"() {
        when:
        BeanIntrospection<?> introspection = buildBeanIntrospection("test.Filter", '''
            package test;

            import java.time.LocalDate;
            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            enum Size { S, M, L }

            @io.micronaut.core.annotation.Introspected
            class Tag {
                private String label;
                public String getLabel() { return label; }
                public void setLabel(String label) { this.label = label; }
            }

            @io.micronaut.core.annotation.Introspected
            class Filter {
                @DefaultValue(" 5 ")
                private int limit;
                private Size size;
                @DefaultValue("{\\"label\\": \\"new\\"}")
                private Tag tag;
                private List<String> words;
                @DefaultValue(" Untitled ")
                private String title;
                private LocalDate since;

                public int getLimit() { return limit; }
                public void setLimit(int limit) { this.limit = limit; }
                public Size getSize() { return size; }
                @DefaultValue("\\"M\\"")
                public void setSize(Size size) { this.size = size; }
                public Tag getTag() { return tag; }
                public void setTag(Tag tag) { this.tag = tag; }
                public List<String> getWords() { return words; }
                public void setWords(@DefaultValue("[\\"a\\"]") List<String> words) { this.words = words; }
                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
                public LocalDate getSince() { return since; }
                public void setSince(@DefaultValue("2020-01-31") LocalDate since) { this.since = since; }
            }
            ''')

        then: "a number, an enum constant, a string and a date, as Micronaut Serialization converts them, with the text of a string as it is"
        bindableDefault(introspection, "limit") == "5"
        bindableDefault(introspection, "size") == "M"
        bindableDefault(introspection, "title") == " Untitled "
        bindableDefault(introspection, "since") == "2020-01-31"
        ["limit", "size", "title", "since"].every { !introspection.getRequiredProperty(it, Object).hasAnnotation(GraphQLInputDefault) }

        and: "the runtime reads the @DefaultValue itself, for which an explicit null takes the default value"
        ["limit", "size", "title", "since"].every { introspection.getRequiredProperty(it, Object).hasAnnotation(DefaultValue) }

        and: "a JSON object or list, which no converter reads from text"
        introspection.getRequiredProperty("tag", Object).stringValue(GraphQLInputDefault).get() == '{label: "new"}'
        introspection.getRequiredProperty("words", Object).stringValue(GraphQLInputDefault).get() == '["a"]'
        bindableDefault(introspection, "tag") == null
        bindableDefault(introspection, "words") == null
    }

    void "the default of an integer may have an exponent or a fraction of zero, and an omitted field and an explicit null take it: #type"() {
        given:
        String source = """
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Filter {
                @DefaultValue(" $value ")
                private $type limit;
                public $type getLimit() { return limit; }
                public void setLimit($type limit) { this.limit = limit; }
            }

            @GraphQLApi
            class Api {
                @Query
                public String limit(Filter filter) { return String.valueOf(filter.getLimit()); }
            }
            """

        expect:
        bindableDefault(buildBeanIntrospection("test.Filter", source), "limit") == bindable
        query('{ omitted: limit(filter: {}) none: limit(filter: {limit: null}) }', compile("test.Api", source)) == [omitted: result, none: result]

        where:
        type                   | value   | bindable | result
        "int"                  | "1.5e2" | "150"    | "150"
        "Short"                | "12.0"  | "12"     | "12"
        "long"                 | "1E3"   | "1000"   | "1000"
        "java.math.BigInteger" | "1.5e2" | "150"    | "150"
        "double"               | "1.5e2" | "1.5e2"  | "150.0"
        "java.math.BigDecimal" | "1.50"  | "1.50"   | "1.50"
    }

    void "a default of null, of a formatted value or of an Optional is carried by @GraphQLInputDefault, and binds"() {
        when:
        String source = '''
            package test;

            import java.time.LocalDate;
            import java.util.Optional;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            record Filter(@DefaultValue("null") Integer limit, @DateFormat("dd/MM/yyyy") @DefaultValue("01/02/2020") LocalDate since,
                          @DefaultValue("5") Optional<Integer> size) {
            }

            @GraphQLApi
            class Api {
                @Query
                public String find(Filter filter) { return filter.toString(); }
            }
            '''
        BeanIntrospection<?> introspection = buildBeanIntrospection("test.Filter", source)
        Path api = compile("test.Api", source)
        TypeDefinitionRegistry registry = new SchemaParser().parse(schema(api))

        then:
        [limit: "null", since: '"01/02/2020"', size: "5"].every { name, value ->
            def metadata = introspection.constructorArguments.find { it.name == name }.annotationMetadata
            metadata.stringValue(GraphQLInputDefault).get() == value && !metadata.stringValue(Bindable, "defaultValue").isPresent()
        }
        inputField(registry, "FilterInput", "limit") == 'limit: Int = null'
        inputField(registry, "FilterInput", "since") == 'since: String = "01/02/2020"'
        inputField(registry, "FilterInput", "size") == 'size: Int = 5'

        expect:
        query('{ find(filter: {}) }', api) == [find: "Filter[limit=null, since=2020-02-01, size=Optional[5]]"]
    }

    void "a simple default of a record component is carried by @Bindable on the constructor parameter"() {
        when:
        BeanIntrospection<?> introspection = buildBeanIntrospection("test.Page", '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            record Page(@DefaultValue("10") int size, @DefaultValue("[1, 2]") java.util.List<Integer> ids) {
            }
            ''')
        def size = introspection.constructorArguments.find { it.name == "size" }
        def ids = introspection.constructorArguments.find { it.name == "ids" }

        then:
        size.annotationMetadata.stringValue(Bindable, "defaultValue").get() == "10"
        !size.annotationMetadata.hasAnnotation(GraphQLInputDefault)
        ids.annotationMetadata.stringValue(GraphQLInputDefault).get() == "[1, 2]"
        !ids.annotationMetadata.stringValue(Bindable, "defaultValue").isPresent()
    }

    void "a schema file must give an input field with @DefaultValue the same default value"() {
        given:
        Path schemaDir = Files.createTempDirectory("schema")
        Files.writeString(schemaDir.resolve("schema.graphqls"), """
            type Query {
                limit(filter: FilterInput): Int
            }
            input FilterInput {
                limit: Int$declared
                tag: TagInput = {weight: 2, label: "new"}
            }
            input TagInput {
                label: String
                weight: Int!
            }
            """)
        String source = '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Tag {
                private String label;
                private int weight;
                public String getLabel() { return label; }
                public void setLabel(String label) { this.label = label; }
                public int getWeight() { return weight; }
                public void setWeight(int weight) { this.weight = weight; }
            }

            @io.micronaut.core.annotation.Introspected
            class Filter {
                @DefaultValue("5")
                private int limit;
                @DefaultValue("{\\"label\\": \\"new\\", \\"weight\\": 2}")
                private Tag tag;
                public int getLimit() { return limit; }
                public void setLimit(int limit) { this.limit = limit; }
                public Tag getTag() { return tag; }
                public void setTag(Tag tag) { this.tag = tag; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public int limit(Filter filter) { return filter.getLimit() * 10 + filter.getTag().getWeight(); }
            }
            '''

        when:
        Path api = null
        Exception failure = null
        try {
            api = compileSchemaFirst("test.Api", source, schemaDir)
        } catch (RuntimeException e) {
            failure = e
        }

        then:
        if (message == null) {
            assert failure == null
            assert query('{ limit(filter: {}) }', api) == [limit: 52]
            assert query('{ limit(filter: {limit: null}) }', api) == [limit: 52]
        } else {
            assert failure != null
            assert failure.message.contains(message)
        }

        where:
        declared | message
        ' = 5'   | null
        ' = 6'   | 'The input field FilterInput.limit has the default value 6 in the schema, but the @DefaultValue of limit gives it 5'
        '!'      | 'The input field FilterInput.limit has no default value in the schema, but the @DefaultValue of limit gives it 5'
    }

    void "@DefaultValue on a method of a model class that is not a setter fails the build: #name"() {
        when:
        compile("test.Api", """
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Filter {
                private String text;
                ${name == "getText" ? '@DefaultValue("x")' : ""}
                public String getText() { return text; }
                public void setText(String text) { this.text = text; }
                ${name == "settle" ? '@DefaultValue("x")' : ""}
                public void settle(String text) { this.text = text; }
                ${name == "set" ? '@DefaultValue("x")' : ""}
                public void set(String text) { this.text = text; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public String find(Filter filter) { return ""; }
            }
            """)

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@DefaultValue of MicroProfile GraphQL is supported on the arguments of a method, and on the field, the"
                + " setter or the parameter of the setter of an input type, not on the method " + name)

        where:
        name << ["getText", "settle", "set"]
    }

    void "an input field default that is not valid fails the build"() {
        when:
        compile("test.Api", '''
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Filter {
                @DefaultValue("1")
                private List<Integer> ids;
                public List<Integer> getIds() { return ids; }
                public void setIds(List<Integer> ids) { this.ids = ids; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public String find(Filter filter) { return ""; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@DefaultValue of MicroProfile GraphQL is not a JSON array for the list field ids: 1")
    }

    void "a default of a record component that is not valid fails the build"() {
        when:
        compile("test.Api", '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            record Page(@DefaultValue("ten") int size) {
            }

            @GraphQLApi
            public class Api {
                @Query
                public String page(Page page) { return ""; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("@DefaultValue of MicroProfile GraphQL is not valid for field size: ten")
    }

    private static String bindableDefault(BeanIntrospection<?> introspection, String property) {
        return introspection.getRequiredProperty(property, Object).stringValue(Bindable, "defaultValue").orElse(null)
    }

    private static String inputField(TypeDefinitionRegistry registry, String type, String name) {
        InputObjectTypeDefinition input = registry.getType(type, InputObjectTypeDefinition).orElseThrow()
        InputValueDefinition field = input.inputValueDefinitions.find { it.name == name }
        return field.name + ": " + AstPrinter.printAst(field.type) + (field.defaultValue == null ? "" : " = " + AstPrinter.printAst(field.defaultValue))
    }

    private static String outputField(TypeDefinitionRegistry registry, String type, String name) {
        ObjectTypeDefinition object = registry.getType(type, ObjectTypeDefinition).orElseThrow()
        FieldDefinition field = object.fieldDefinitions.find { it.name == name }
        return field.name + ": " + AstPrinter.printAst(field.type)
    }
}
