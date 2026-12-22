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

import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.graphql.annotation.Argument
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.GraphQLName
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.inject.BeanDefinition

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.language.AstPrinter
import graphql.language.InputObjectTypeDefinition
import graphql.language.ObjectTypeDefinition
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext

import javax.tools.JavaFileObject
import java.nio.file.Files
import java.nio.file.Path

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

            @Query
            public String getaway() { return ""; }

            public String getOrigin(@Source(name = "home") Book book) { return ""; }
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

        and: "a name that only starts with the letters of a prefix is kept"
        method(definition, "getaway").stringValue(Query).get() == "getaway"

        and: "@Source names the field of the source's type"
        method(definition, "getOrigin").stringValue(Field).get() == "home"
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

    void "a property without a field of its name is mapped by the annotations of its accessors"() {
        when:
        String sdl = buildAndReadResourceAsString(GENERATED, '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Hero {
                private final java.util.Map<String, Object> values = new java.util.HashMap<>();
                @Name("alias")
                public String getName() { return (String) values.get("name"); }
                @Name("called")
                public void setName(String name) { values.put("name", name); }
                @Ignore
                public String getSecret() { return (String) values.get("secret"); }
                public void setSecret(String secret) { values.put("secret", secret); }
                public Integer getRank() { return (Integer) values.get("rank"); }
                @DefaultValue("3")
                public void setRank(Integer rank) { values.put("rank", rank); }
                @DateFormat("yyyy")
                public java.time.LocalDate getSince() { return (java.time.LocalDate) values.get("since"); }
                public void setSince(java.time.LocalDate since) { values.put("since", since); }
                @Ignore
                public void setPassword(String password) { values.put("password", password); }
            }

            @GraphQLApi
            class Api {
                @Query
                public Hero hero(Hero hero) { return hero; }
            }
            ''')
        TypeDefinitionRegistry registry = new SchemaParser().parse(sdl)

        then:
        registry.getType("Hero", ObjectTypeDefinition).orElseThrow().fieldDefinitions*.name as Set == ["alias", "rank", "since"] as Set
        InputObjectTypeDefinition input = registry.getType("HeroInput", InputObjectTypeDefinition).orElseThrow()
        input.inputValueDefinitions*.name as Set == ["called", "secret", "rank", "since"] as Set
        AstPrinter.printAst(input.inputValueDefinitions.find { it.name == "rank" }.defaultValue) == "3"
        AstPrinter.printAst(input.inputValueDefinitions.find { it.name == "since" }.type) == "String"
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
        sdl.contains('  "Described book"\n  book(\n    "Described title argument"\n    title: String\n  ): Book\n')
        sdl.contains('  "Lists the books."\n  books(\n    "the genre of the books"\n    genre: Genre\n  ): [Book]\n')
        sdl.contains('"A published book."\ntype Book {\n  "Described title"\n  title: String\n  "The genre of the book."\n  genre: Genre\n}')
        sdl.contains('"Described genre"\nenum Genre {\n  "Described fiction"\n  FICTION\n  "Stories of the past."\n  HISTORY\n}')
    }


    void "the @Name and @Description of a @GraphQLApi class are not those of its operations, and are warned of"() {
        given:
        List<String> warnings = []

        when:
        Path classes = compile('test.Api', '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Book {
                public String getIsbn() { return ""; }
            }

            @Name("library")
            @Description("The library")
            @GraphQLApi
            public class Api {
                @Query
                public String getTitle() { return ""; }

                @Query
                public java.time.LocalDate published() { return null; }

                @Query
                @Name("writer")
                @Description("Its author")
                public String author() { return ""; }

                @Mutation
                public String setTitle(String title) { return title; }

                public int length(@Source Book book) { return 0; }

                @Query
                public Book book() { return null; }
            }
            ''', warnings)
        String sdl = Files.readString(classes.resolve(GENERATED))

        then:
        sdl.contains('  title: String\n')
        sdl.contains('  "ISO-8601"\n  published: Date\n')
        sdl.contains('  "Its author"\n  writer: String\n')
        sdl.contains('  title(title: String): String\n')
        sdl.contains('  length: Int!\n')
        !sdl.contains('library')

        and:
        warnings.any { it.contains("@Name on the @GraphQLApi class test.Api has no effect, as the class is not a type of the GraphQL schema. Put it on the methods whose fields it names") }
        warnings.any { it.contains("@Description on the @GraphQLApi class test.Api has no effect, as the class is not a type of the GraphQL schema. Put it on the methods whose fields it describes") }
    }

    void "the @JsonbProperty and @JsonbTransient of JSON-B name and leave out what MicroProfile GraphQL names and leaves out"() {
        given: "no schema files, so the schema is generated"
        String source = '''
            package test;

            import jakarta.json.bind.annotation.JsonbProperty;
            import jakarta.json.bind.annotation.JsonbTransient;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Hero {
                @JsonbProperty("colorOfCostume")
                private String costumeColor;
                private String secret;
                private String enemies;
                public String getCostumeColor() { return costumeColor; }
                public void setCostumeColor(String costumeColor) { this.costumeColor = costumeColor; }
                @JsonbTransient
                public String getSecret() { return secret; }
                public void setSecret(String secret) { this.secret = secret; }
                public String getEnemies() { return enemies; }
                @JsonbTransient
                public void setEnemies(String enemies) { this.enemies = enemies; }
            }

            @GraphQLApi
            class Api {
                @Mutation
                public Hero save(Hero hero) { return hero; }

                @Query
                @JsonbProperty("testIntPrimitive")
                public int intPrimitive() { return 1; }
            }
            '''

        when:
        String sdl = buildAndReadResourceAsString(GENERATED, source)

        then:
        sdl.contains("testIntPrimitive: Int!")
        sdl.contains("type Hero {\n  colorOfCostume: String\n  enemies: String\n}")
        sdl.contains("input HeroInput {\n  colorOfCostume: String\n  secret: String\n}")

        when: "the runtime reads the name of the property"
        BeanIntrospection<?> introspection = buildBeanIntrospection("test.Hero", source)

        then:
        introspection.getRequiredProperty("costumeColor", String).stringValue(GraphQLName).get() == "colorOfCostume"

    }

    void "@Query with a name on a getter of a model class names its field in the object type, unless @Name does"() {
        given: "no schema files, so the schema is generated"
        String source = '''
            package test;

            import java.util.List;
            import jakarta.json.bind.annotation.JsonbTransient;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Hero {
                private List<String> namesOfKnownEnemies = List.of("Whiplash");
                private String alias = "Shellhead";
                @Query("knownEnemies")
                public List<String> getNamesOfKnownEnemies() { return namesOfKnownEnemies; }
                @JsonbTransient
                public void setNamesOfKnownEnemies(List<String> namesOfKnownEnemies) { this.namesOfKnownEnemies = namesOfKnownEnemies; }
                @Query("ignored")
                @Name("nickname")
                public String getAlias() { return alias; }
                public void setAlias(String alias) { this.alias = alias; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public Hero hero() { return new Hero(); }

                @Mutation
                public Hero save(Hero hero) { return hero; }
            }
            '''

        when:
        Path module = compile("test.Api", source)
        String sdl = schema(module)

        then:
        sdl.contains("type Hero {\n  knownEnemies: [String]\n  nickname: String\n}")
        sdl.contains("input HeroInput {\n  alias: String\n}")

        and: "the runtime reads the field from the property"
        query("{ hero { knownEnemies nickname } }", module) == [hero: [knownEnemies: ["Whiplash"], nickname: "Shellhead"]]
    }

    @spock.lang.Unroll
    void "@Name takes precedence over @JsonbProperty when #order"() {
        given: "no schema files, so the schema is generated"
        String source = '''
            package test;

            import jakarta.json.bind.annotation.JsonbProperty;
            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Hero {
                ANNOTATIONS("Field")
                private String costumeColor;
                public String getCostumeColor() { return costumeColor; }
                public void setCostumeColor(String costumeColor) { this.costumeColor = costumeColor; }
            }

            @GraphQLApi
            class Api {
                @Mutation
                public Hero save(Hero hero) { return hero; }

                @Query
                ANNOTATIONS("Query")
                public int power(ANNOTATIONS("Argument") int level) { return level; }
            }
            '''.replace('ANNOTATIONS("Field")', annotations("Field"))
            .replace('ANNOTATIONS("Query")', annotations("Query"))
            .replace('ANNOTATIONS("Argument")', annotations("Argument"))

        when:
        String sdl = buildAndReadResourceAsString(GENERATED, source)

        then:
        sdl.contains("nameQuery(nameArgument: Int!): Int!")
        sdl.contains("type Hero {\n  nameField: String\n}")
        sdl.contains("input HeroInput {\n  nameField: String\n}")
        !sdl.contains("jsonb")

        when: "the runtime reads the name of the property"
        BeanIntrospection<?> introspection = buildBeanIntrospection("test.Hero", source)

        then:
        introspection.getRequiredProperty("costumeColor", String).stringValue(GraphQLName).get() == "nameField"

        and: "the introspection keeps @Name beside the GraphQL name mapped from it"
        introspection.getRequiredProperty("costumeColor", String).stringValue("org.eclipse.microprofile.graphql.Name").get() == "nameField"


        where:
        order                        | annotations
        "@Name is declared first"    | { String it -> "@Name(\"name$it\") @JsonbProperty(\"jsonb$it\")" }
        "@JsonbProperty is declared first" | { String it -> "@JsonbProperty(\"jsonb$it\") @Name(\"name$it\")" }
    }

    void "a model compiled apart, with @JsonbProperty declared before @Name, is named by @Name in the schema and at runtime"() {
        given: "no schema files, so the schema is generated"

        when: "the model is compiled, as a dependency of the resolvers"
        Path model = compile("test.model.Hero", '''
            package test.model;

            import jakarta.json.bind.annotation.JsonbProperty;
            import org.eclipse.microprofile.graphql.Name;

            @io.micronaut.core.annotation.Introspected
            public class Hero {
                @JsonbProperty("jsonbColor")
                @Name("nameColor")
                private String costumeColor = "Brown";
                public String getCostumeColor() { return costumeColor; }
                public void setCostumeColor(String costumeColor) { this.costumeColor = costumeColor; }
            }
            ''')

        and: "the resolvers are compiled against it, where no visitor sees the model"
        Path resolvers = withClassPath(model) {
            compile("test.Api", '''
                package test;

                import org.eclipse.microprofile.graphql.*;
                import test.model.Hero;

                @GraphQLApi
                public class Api {
                    @Query
                    public Hero hero() { return new Hero(); }
                }
                ''')
        }

        then:
        String sdl = Files.readString(resolvers.resolve(GENERATED))
        sdl.contains("type Hero {\n  nameColor: String\n}")
        !sdl.contains("jsonb")

        when: "the field is queried by @Name"
        ApplicationContext context = ApplicationContext.builder()
            .classLoader(new URLClassLoader([model.toUri().toURL(), resolvers.toUri().toURL()] as URL[], getClass().classLoader))
            .start()
        ExecutionResult result = context.getBean(GraphQL).execute("{ hero { nameColor } }")

        then:
        result.errors.empty
        result.data == [hero: [nameColor: "Brown"]]

        cleanup:
        context?.close()
    }

    void "the fields of a model compiled without the mappers read the properties the schema bound them to"() {
        given: "no schema files, so the schema is generated"

        when: "the model is compiled by a dependency without Micronaut GraphQL for MicroProfile"
        Path model = compileWithoutMappers("test.model.Paint", PAINT)

        and: "the resolvers are compiled with it, with the mappers"
        Path resolvers = withClassPath(model) {
            compile("test.Api", '''
                package test;

                import org.eclipse.microprofile.graphql.*;
                import test.model.Paint;

                @GraphQLApi
                public class Api {
                    @Query
                    public Paint paint() { return new Paint(); }
                }
                ''')
        }

        then: "the schema names the fields by @Name and @JsonbProperty, which the introspection of the model does not"
        Files.readString(resolvers.resolve(GENERATED))
            .contains("type Paint {\n  shade: String\n  right: String\n  left: String\n  hue: String\n}")
        def introspection = BeanIntrospection.getIntrospection(new URLClassLoader([model.toUri().toURL()] as URL[], getClass().classLoader).loadClass("test.model.Paint"))
        !introspection.getRequiredProperty("color", String).hasAnnotation(GraphQLName)

        expect:
        query(model, resolvers, "{ paint { shade left right hue } }") == [paint: [shade: "Brown", left: "right value", right: "left value", hue: "Sepia"]]

    }

    void "the fields of a model compiled with the mappers read the properties that resolvers compiled without them bound them to"() {
        given: "no schema files, so the schema is generated"

        when: "the model is compiled with Micronaut GraphQL for MicroProfile"
        Path model = compile("test.model.Paint", PAINT)

        and: "the resolvers are compiled by a module without it"
        Path resolvers = withClassPath(model) {
            compileWithoutMappers("test.Api", '''
                package test;

                import io.micronaut.graphql.annotation.GraphQLApi;
                import io.micronaut.graphql.annotation.Query;
                import test.model.Paint;

                @GraphQLApi
                public class Api {
                    @Query
                    public Paint paint() { return new Paint(); }
                }
                ''')
        }

        then: "the schema names the fields by the properties, which the introspection of the model does not"
        Files.readString(resolvers.resolve(GENERATED))
            .contains("type Paint {\n  color: String\n  left: String\n  right: String\n  tint: String\n}")

        expect:
        query(model, resolvers, "{ paint { color left right tint } }") == [paint: [color: "Brown", left: "left value", right: "right value", tint: "Sepia"]]

    }

    void "the input fields of a model compiled without the mappers set the properties and constructor parameters the schema bound them to"() {
        given: "no schema files, so the schema is generated"

        when: "the model is compiled by a dependency without Micronaut GraphQL for MicroProfile"
        Path model = compileWithoutMappers("test.model.Inputs", INPUTS)

        and: "the resolvers are compiled with it, with the mappers"
        Path resolvers = withClassPath(model) {
            compile("test.Api", '''
                package test;

                import org.eclipse.microprofile.graphql.*;
                import test.model.Inputs;

                @GraphQLApi
                public class Api {
                    @Query
                    public String version() { return ""; }
                    @Mutation
                    public String mix(@Name("paint") Inputs.Paint paint) { return paint.getColor(); }
                    @Mutation
                    public String blend(@Name("tint") Inputs.Tint tint) { return tint.color() + "/" + tint.shade(); }
                }
                ''')
        }

        then: "the schema names the input fields by @JsonbProperty and @Name, which the introspection of the model does not"
        String sdl = Files.readString(resolvers.resolve(GENERATED))
        sdl.contains("input PaintInput {\n  shade: String\n}")
        sdl.contains("input TintInput {\n  shade: String\n  color: String\n}")

        expect: "the resolvers receive the values sent for those fields"
        query(model, resolvers, 'mutation { mix(paint: {shade: "Brown"}) blend(tint: {shade: "Brown", color: "Sepia"}) }') ==
                [mix: "Brown", blend: "Brown/Sepia"]

    }

    void "the input fields of a model compiled with the mappers set the properties and constructor parameters that resolvers compiled without them bound them to"() {
        given: "no schema files, so the schema is generated"

        when: "the model is compiled with Micronaut GraphQL for MicroProfile"
        Path model = compile("test.model.Inputs", INPUTS)

        and: "the resolvers are compiled by a module without it"
        Path resolvers = withClassPath(model) {
            compileWithoutMappers("test.Api", '''
                package test;

                import io.micronaut.graphql.annotation.GraphQLApi;
                import io.micronaut.graphql.annotation.Mutation;
                import io.micronaut.graphql.annotation.Query;
                import test.model.Inputs;

                @GraphQLApi
                public class Api {
                    @Query
                    public String version() { return ""; }
                    @Mutation
                    public String mix(Inputs.Paint paint) { return paint.getColor(); }
                    @Mutation
                    public String blend(Inputs.Tint tint) { return tint.color() + "/" + tint.shade(); }
                }
                ''')
        }

        then: "the schema names the input fields by the properties and parameters, which the introspection of the model does not"
        String sdl = Files.readString(resolvers.resolve(GENERATED))
        sdl.contains("input PaintInput {\n  color: String\n}")
        sdl.contains("input TintInput {\n  color: String\n  shade: String\n}")

        expect: "the resolvers receive the values sent for those fields"
        query(model, resolvers, 'mutation { mix(paint: {color: "Brown"}) blend(tint: {color: "Brown", shade: "Sepia"}) }') ==
                [mix: "Brown", blend: "Brown/Sepia"]

    }

    void "the fields of the subtypes of a sealed type from a model compiled without the mappers read the properties the schema bound them to"() {
        given: "no schema files, so the schema is generated"

        when: "the model is compiled by a dependency without Micronaut GraphQL for MicroProfile"
        Path model = compileWithoutMappers("test.model.Palette", '''
            package test.model;

            import io.micronaut.core.annotation.Introspected;
            import org.eclipse.microprofile.graphql.Name;

            public final class Palette {
                public sealed interface Pigment permits Paint, Ink {}

                public sealed interface Colorant permits Dye {
                    String getName();
                }

                @Introspected
                public static final class Paint implements Pigment {
                    @Name("shade")
                    public String getColor() { return "Brown"; }
                }

                @Introspected
                public static final class Ink implements Pigment {
                    @Name("tone")
                    public String getColor() { return "Black"; }
                }

                @Introspected
                public static final class Dye implements Colorant {
                    public String getName() { return "Woad"; }
                    @Name("shade")
                    public String getColor() { return "Indigo"; }
                }
            }
            ''')

        and: "the resolvers return its sealed types, as a union and as an interface"
        Path resolvers = withClassPath(model) {
            compile("test.Api", '''
                package test;

                import org.eclipse.microprofile.graphql.*;
                import test.model.Palette;

                @GraphQLApi
                public class Api {
                    @Query
                    public Palette.Pigment paint() { return new Palette.Paint(); }

                    @Query
                    public Palette.Pigment ink() { return new Palette.Ink(); }

                    @Query
                    public Palette.Colorant colorant() { return new Palette.Dye(); }
                }
                ''')
        }

        then:
        String sdl = Files.readString(resolvers.resolve(GENERATED))
        sdl.contains("union Pigment")
        sdl.contains("interface Colorant")

        expect:
        query(model, resolvers, '''{
            paint { ... on Paint { shade } ... on Ink { tone } }
            ink { ... on Paint { shade } ... on Ink { tone } }
            colorant { name ... on Dye { shade } }
        }''') == [paint: [shade: "Brown"], ink: [tone: "Black"], colorant: [name: "Woad", shade: "Indigo"]]

    }

    void "each class of a type of the schema reads a field from the property the schema bound it to in that class"() {
        given: "a schema whose type Paint two classes of a model compiled without the mappers are bound to"
        Path schemaDir = Files.createTempDirectory("schema")
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query {
                paint: Paint
                otherPaint: Paint
            }
            type Paint {
                shade: String
            }
            ''')

        when:
        Path model = compileWithoutMappers("test.model.Paints", '''
            package test.model;

            import io.micronaut.core.annotation.Introspected;
            import org.eclipse.microprofile.graphql.Name;

            public final class Paints {
                @Introspected
                public static final class Paint {
                    @Name("shade")
                    public String getColor() { return "Brown"; }
                }

                @Introspected
                public static final class OtherPaint {
                    public String getShade() { return "Umber"; }
                }
            }
            ''')
        Path resolvers = withClassPath(model) {
            compileSchemaFirst("test.Api", '''
                package test;

                import org.eclipse.microprofile.graphql.*;
                import test.model.Paints;

                @GraphQLApi
                public class Api {
                    @Query
                    public Paints.Paint paint() { return new Paints.Paint(); }

                    @Query
                    public Paints.OtherPaint otherPaint() { return new Paints.OtherPaint(); }
                }
                ''', schemaDir)
        }

        then:
        query(model, resolvers, "{ paint { shade } otherPaint { shade } }") == [paint: [shade: "Brown"], otherPaint: [shade: "Umber"]]

        and: "the generated class of the module binds the field to a property of each class"
        index(resolvers, "field").containsAll(
            ['test.model.Paints$Paint#shade=color', 'test.model.Paints$OtherPaint#shade=shade'])

    }

    @spock.lang.Unroll
    void "a subclass of a model compiled without the mappers reads each field from the property the schema bound it to in its class or a superclass, with #introspected"() {
        given: "a schema whose type Paint and DetailedPaint the classes of a model compiled without the mappers are bound to"
        Path schemaDir = Files.createTempDirectory("schema")
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query {
                paint: Paint
                detailedPaint: DetailedPaint
            }
            type Paint {
                shade: String
            }
            type DetailedPaint {
                finish: String
            }
            ''')

        when:
        Path model = compileWithoutMappers("test.model.Paints", '''
            package test.model;

            import io.micronaut.core.annotation.Introspected;
            import org.eclipse.microprofile.graphql.Name;

            public final class Paints {
                @Introspected
                public static class Paint {
                    @Name("shade")
                    public String getColor() { return "Brown"; }
                }

                INTROSPECTED
                public static class DetailedPaint extends Paint {
                    public String getFinish() { return "Matte"; }
                }
            }
            '''.replace("INTROSPECTED", introspected))
        Path resolvers = withClassPath(model) {
            compileSchemaFirst("test.Api", '''
                package test;

                import org.eclipse.microprofile.graphql.*;
                import test.model.Paints;

                @GraphQLApi
                public class Api {
                    @Query
                    public Paints.Paint paint() { return new Paints.DetailedPaint(); }

                    @Query
                    public Paints.DetailedPaint detailedPaint() { return new Paints.DetailedPaint(); }
                }
                ''', schemaDir)
        }

        then: "the same DetailedPaint is read as a Paint and as a DetailedPaint"
        query(model, resolvers, "{ paint { shade } detailedPaint { finish } }") == [paint: [shade: "Brown"], detailedPaint: [finish: "Matte"]]


        where: "an introspection of the subclass with the properties of Paint, and one without"
        introspected << ['@Introspected', '@Introspected(includes = "finish")']
    }

    void "a GraphQL bean of the application reads the properties its own schema names, whatever the processor bound fields to"() {
        given: "no schema files, so the schema is generated"

        when: "the model is compiled by a dependency without Micronaut GraphQL for MicroProfile"
        Path model = compileWithoutMappers("test.model.Paint", PAINT)

        and: "the resolvers are compiled with the mappers, beside a GraphQL bean built by hand"
        Path resolvers = withClassPath(model) {
            compile("test.Api", '''
                package test;

                import graphql.GraphQL;
                import graphql.schema.idl.RuntimeWiring;
                import graphql.schema.idl.SchemaGenerator;
                import graphql.schema.idl.SchemaParser;
                import io.micronaut.context.annotation.Factory;
                import jakarta.inject.Singleton;
                import org.eclipse.microprofile.graphql.*;
                import test.model.Paint;

                @GraphQLApi
                public class Api {
                    @Query
                    public Paint paint() { return new Paint(); }
                }

                @Factory
                class HandBuilt {
                    @Singleton
                    GraphQL graphQL() {
                        var registry = new SchemaParser().parse("type Query { paint: Paint } type Paint { left: String right: String }");
                        var wiring = RuntimeWiring.newRuntimeWiring()
                            .type("Query", type -> type.dataFetcher("paint", environment -> new Paint()))
                            .build();
                        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build();
                    }
                }
                ''')
        }

        then: "the processor bound the fields of the generated schema, which the bean does not use, to the swapped properties"
        index(resolvers, "field")
            .containsAll(["test.model.Paint#left=right", "test.model.Paint#right=left"])

        and:
        query(model, resolvers, "{ paint { left right } }") == [paint: [left: "left value", right: "right value"]]

    }

    void "a code registry of a configurer without a default data fetcher keeps the one that reads the properties the schema bound fields to"() {
        given: "no schema files, so the schema is generated"

        when: "the model is compiled by a dependency without Micronaut GraphQL for MicroProfile"
        Path model = compileWithoutMappers("test.model.Paint", PAINT)

        and: "the resolvers are compiled with the mappers, with a configurer that replaces the code registry"
        Path resolvers = withClassPath(model) {
            compile("test.Api", '''
                package test;

                import graphql.schema.GraphQLCodeRegistry;
                import io.micronaut.graphql.binding.RuntimeWiringConfigurer;
                import jakarta.inject.Singleton;
                import org.eclipse.microprofile.graphql.*;
                import test.model.Paint;

                @GraphQLApi
                public class Api {
                    @Query
                    public Paint paint() { return new Paint(); }
                }

                @Singleton
                class CodeRegistry implements RuntimeWiringConfigurer {
                    @Override
                    public void configure(graphql.schema.idl.RuntimeWiring.Builder builder) {
                        builder.codeRegistry(GraphQLCodeRegistry.newCodeRegistry());
                    }
                }
                ''')
        }

        then:
        query(model, resolvers, "{ paint { shade } }") == [paint: [shade: "Brown"]]

    }

    void "a default data fetcher of the application replaces the one that reads the properties the schema bound fields to"() {
        given: "no schema files, so the schema is generated"

        when:
        Path resolvers = compile("test.Api", '''
            package test;

            import graphql.schema.DataFetcher;
            import graphql.schema.GraphQLCodeRegistry;
            import io.micronaut.graphql.binding.RuntimeWiringConfigurer;
            import jakarta.inject.Singleton;
            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            public class Api {
                @Query
                public Book book() { return new Book("Micronaut GraphQL"); }
            }

            @io.micronaut.core.annotation.Introspected
            record Book(String title) {}

            @Singleton
            class DefaultFetcher implements RuntimeWiringConfigurer {
                @Override
                public void configure(graphql.schema.idl.RuntimeWiring.Builder builder) {
                    DataFetcher<Object> custom = environment -> "custom";
                    builder.codeRegistry(GraphQLCodeRegistry.newCodeRegistry().defaultDataFetcher(environment -> custom));
                }
            }
            ''')

        then:
        query(resolvers, resolvers, "{ book { title } }") == [book: [title: "custom"]]

        and: "the processor bound the field to its property"
        index(resolvers, "field").contains("test.Book#title=title")

    }

    /**
     * Its fields are named apart from its properties: two of them by the name of the other.
     */
    private static final String PAINT = '''
        package test.model;

        import jakarta.json.bind.annotation.JsonbProperty;
        import org.eclipse.microprofile.graphql.Name;

        @io.micronaut.core.annotation.Introspected
        public class Paint {
            @Name("shade")
            public String getColor() { return "Brown"; }
            @Name("right")
            public String getLeft() { return "left value"; }
            @Name("left")
            public String getRight() { return "right value"; }
            @JsonbProperty("hue")
            public String getTint() { return "Sepia"; }
        }
        '''

    /**
     * Input types whose fields are named apart from their properties and constructor
     * parameters: those of the record by the name of the other.
     */
    private static final String INPUTS = '''
        package test.model;

        import jakarta.json.bind.annotation.JsonbProperty;
        import org.eclipse.microprofile.graphql.Name;

        public class Inputs {
            @io.micronaut.core.annotation.Introspected
            public static class Paint {
                private String color;
                @JsonbProperty("shade")
                public String getColor() { return color; }
                public void setColor(String color) { this.color = color; }
            }

            @io.micronaut.core.annotation.Introspected
            public record Tint(@Name("shade") String color, @Name("color") String shade) {
            }
        }
        '''

    /**
     * Runs a query against the classes of a model and of the resolvers compiled apart.
     */
    private Map<String, Object> query(Path model, Path resolvers, String query) {
        URLClassLoader loader = new URLClassLoader([model.toUri().toURL(), resolvers.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).start()
        try {
            ExecutionResult result = context.getBean(GraphQL).execute(query)
            assert result.errors.empty
            return result.data
        } finally {
            context.close()
        }
    }

    void "a nested class with @Type is named without its enclosing class as an input type"() {
        given: "no schema files, so the schema is generated"

        when:
        String sdl = buildAndReadResourceAsString(GENERATED, '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            class Outer {
                @io.micronaut.core.annotation.Introspected
                @Type("Mantle")
                public static class Cape {
                    private String color;
                    public String getColor() { return color; }
                    public void setColor(String color) { this.color = color; }
                }
            }

            @GraphQLApi
            class Api {
                @Mutation
                public Outer.Cape wear(Outer.Cape cape) { return cape; }

                @Query
                public String version() { return ""; }
            }
            ''')

        then:
        sdl.contains("wear(cape: CapeInput): Mantle")
        sdl.contains("input CapeInput {\n  color: String\n}")
        !sdl.contains('$')

    }

    void "a wildcard of an operation has the type of its upper bound, in the schema and at runtime"() {
        given: "no schema files, so the schema is generated"
        String source = '''
            package test;

            import java.util.List;
            import org.eclipse.microprofile.graphql.*;

            enum Genre { FICTION, HISTORY }

            @io.micronaut.core.annotation.Introspected
            class Shelf {
                private List<? extends Genre> genres;
                public List<? extends Genre> getGenres() { return genres; }
                public void setGenres(List<? extends Genre> genres) { this.genres = genres; }
            }

            @GraphQLApi
            public class Api {
                @Query
                public List<? extends @NonNull Shelf> shelves(List<? extends Shelf> like) { return like; }

                public List<? extends Genre> first(@Source List<? extends Shelf> shelves) {
                    return shelves.stream().map(shelf -> shelf.getGenres().get(0)).toList();
                }
            }
            '''

        when:
        Path module = compile("test.Api", source)
        String sdl = schema(module)

        then:
        sdl.contains("shelves(like: [ShelfInput]): [Shelf!]")
        sdl.contains("type Shelf {\n  genres: [Genre]\n  first: Genre\n}")
        sdl.contains("input ShelfInput {\n  genres: [Genre]\n}")

        and:
        query("{ shelves(like: [{genres: [HISTORY, FICTION]}]) { genres first } }", module) ==
                [shelves: [[genres: ["HISTORY", "FICTION"], first: "HISTORY"]]]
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

    void "@Interface and @Enum name their types, whatever @Name says, and whatever @Input names"() {
        when:
        String sdl = buildAndReadResourceAsString(GENERATED, '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @org.eclipse.microprofile.graphql.Enum("Kind") @Name("Ignored")
            enum HeroKind { HUMAN, GOD }

            @org.eclipse.microprofile.graphql.Enum @Name("Rank")
            enum HeroRank { FIRST, SECOND }

            @io.micronaut.core.annotation.Introspected
            @Interface("Character") @Name("IgnoredToo")
            sealed interface HeroCharacter permits Hero { String getName(); }

            @io.micronaut.core.annotation.Introspected
            @Interface("Place") @Input("PlaceInput")
            sealed interface HeroPlace permits City { String getName(); }

            @io.micronaut.core.annotation.Introspected
            record City(String name) implements HeroPlace {
                @Override
                public String getName() { return name; }
            }

            @io.micronaut.core.annotation.Introspected
            record Hero(String name, HeroKind kind, HeroRank rank) implements HeroCharacter {
                @Override
                public String getName() { return name; }
            }

            @GraphQLApi
            class Api {
                @Query
                public HeroCharacter character(HeroKind kind, HeroRank rank) { return null; }

                @Query
                public HeroPlace place() { return null; }
            }
            ''')

        then:
        sdl.contains("enum Kind {")
        sdl.contains("enum Rank {")
        sdl.contains("interface Character {")
        sdl.contains("interface Place {")
        sdl.contains("character(kind: Kind, rank: Rank): Character")
        !sdl.contains("Ignored")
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
