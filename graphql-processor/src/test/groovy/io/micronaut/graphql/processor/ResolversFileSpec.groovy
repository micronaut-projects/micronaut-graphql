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

import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import spock.lang.Specification
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * The list of the resolver methods of a module that the processor writes next to the generated
 * schema.
 */
class ResolversFileSpec extends Specification {

    static final String SCHEMA = '''
        type Query {
            book(id: ID!): Book
            books(first: Int, titles: [String!]!): [Book]
            later(id: ID!): Book
            matrix(names: [String!]!, pages: [Int!]!, scale: Int!): Int
            part: Part
        }
        type Mutation { rename(title: String!): Book }
        type Book { title: String author: String reviews: [String] }
        type Part { label: String pages: Int }
        '''

    /**
     * The lines of the API below. KotlinIncrementalSpec has the lines that need Kotlin.
     */
    static final String LINES = '''\
        Book.author = app.BookApi#author(java.util.List) @Batched(50) @Secured["ADMIN", "${app.editor-role}"] @ExecuteOn("io")
        Book.reviews = app.BookApi#reviews(java.util.Set) @Batched @Secured["isAuthenticated()"]
        Mutation.rename = app.BookApi#rename(java.lang.String) @DenyAll
        Part.pages = app.PartApi#pages(app.Book$Part)
        Query.book = app.BookApi#find(java.lang.String) @Secured["isAuthenticated()"]
        Query.books = app.BookApi#books(java.lang.Integer, java.util.List) @RolesAllowed["ADMIN", "EDITOR"]
        Query.later = app.BookApi#later(java.lang.String) @Secured["isAuthenticated()"]
        Query.matrix = app.BookApi#matrix(java.lang.String[], int[], int) @PermitAll
        Query.part = app.PartApi#part()
        '''.stripIndent()

    static final String IMPORTS = '''
        package app;

        import io.micronaut.core.annotation.Introspected;
        import io.micronaut.graphql.annotation.*;
        import io.micronaut.scheduling.annotation.ExecuteOn;
        import io.micronaut.security.annotation.Secured;
        import jakarta.annotation.security.*;
        import java.util.*;
        import java.util.concurrent.CompletionStage;
        '''

    /**
     * An API whose source is both Java and Groovy.
     */
    static final String API = IMPORTS + '''
        @Introspected
        class Book {
            public String getTitle() { return null; }

            @Introspected
            static class Part {
                public String getLabel() { return null; }
            }
        }

        @GraphQLApi
        @Secured("isAuthenticated()")
        class BookApi {
            @Query("book")
            Book find(String id) { return null; }

            @Query
            @RolesAllowed(["ADMIN", "EDITOR"])
            List<Book> books(Integer first, List<String> titles) { return null; }

            @Query
            CompletionStage<Book> later(String id) { return null; }

            @Query
            @PermitAll
            Integer matrix(String[] names, int[] pages, int scale) { return null; }

            @Mutation
            @DenyAll
            Book rename(String title) { return null; }

            @Field
            @Batched(maxBatchSize = 50)
            @Secured(["ADMIN", '${app.editor-role}'])
            @ExecuteOn("io")
            List<String> author(@Source List<Book> books) { return null; }

            @Field
            @Batched
            Map<Book, List<String>> reviews(@Source Set<Book> books) { return null; }
        }

        @GraphQLApi
        class PartApi {
            @Query
            Book.Part part() { return null; }

            @Field(type = "Part")
            Integer pages(@Source Book.Part part) { return null; }
        }
        '''

    @TempDir
    Path dir

    void cleanup() {
        System.clearProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION)
        System.clearProperty(ModuleWriter.MODULE_OPTION)
    }

    void "a schema-first module lists its resolver methods, and the same API in #language gives the same lines"() {
        when:
        Path classes = language == "Java" ? compile(java(API), SCHEMA) : compileGroovy(API, SCHEMA)

        then:
        Files.readString(classes.resolve(ModuleWriter.resolvers("test"))) == LINES

        where:
        language << ["Java", "Groovy"]
    }

    void "the order of the classes in the sources does not change a byte"() {
        given:
        String source = java(API)
        int bookApi = source.indexOf("@GraphQLApi")
        int partApi = source.lastIndexOf("@GraphQLApi")

        when:
        byte[] first = Files.readAllBytes(compile(source, SCHEMA).resolve(ModuleWriter.resolvers("test")))
        byte[] second = Files.readAllBytes(compile(source.substring(0, bookApi) + source.substring(partApi) + source.substring(bookApi, partApi), SCHEMA)
                .resolve(ModuleWriter.resolvers("test")))

        then:
        first == second
    }

    void "a method that moves to another class changes its line, and nothing in the generated schema"() {
        given:
        String method = '@Query @Secured("ADMIN") String b() { return null; }'
        String other = '@Query String a() { return null; }'

        when:
        Path before = compile(IMPORTS + "@GraphQLApi class First { $other $method } @GraphQLApi class Second { }")
        Path after = compile(IMPORTS + "@GraphQLApi class First { $other } @GraphQLApi class Second { $method }")

        then:
        lines(before) == ["Query.a = app.First#a()", 'Query.b = app.First#b() @Secured["ADMIN"]']
        lines(after) == ["Query.a = app.First#a()", 'Query.b = app.Second#b() @Secured["ADMIN"]']
        Files.readString(before.resolve(ModuleWriter.generatedSchema("test"))) == Files.readString(after.resolve(ModuleWriter.generatedSchema("test")))
    }

    void "a line has what applies to the method: #description"() {
        expect:
        lines(compile(IMPORTS + source)) == expected

        where:
        description                                    | expected                                                                 | source
        "the rule of the method, not of its class"     | ["Query.a = app.Api#a() @PermitAll"]                                     | '@GraphQLApi @DenyAll class Api { @Query @PermitAll String a() { return null; } }'
        "two annotations of the same roles"            | ['Query.a = app.Api#a() @RolesAllowed["ADMIN"]']                         | '@GraphQLApi class Api { @Query @Secured("ADMIN") @RolesAllowed("ADMIN") String a() { return null; } }'
        "the one of two that the runtime takes"        | ['Query.a = app.Api#a() @Secured["ADMIN"]']                              | '@GraphQLApi class Api { @Query @PermitAll @Secured("ADMIN") String a() { return null; } }'
        "@DenyAll before any other"                    | ["Query.a = app.Api#a() @DenyAll"]                                       | '@GraphQLApi class Api { @Query @Secured("ADMIN") @DenyAll String a() { return null; } }'
        "no roles"                                     | ["Query.a = app.Api#a() @RolesAllowed[]"]                                | '@GraphQLApi class Api { @Query @RolesAllowed({}) String a() { return null; } }'
        "the rule of an annotation of the application" | ['Query.a = app.Api#a() @RolesAllowed["ADMIN"]']                         | '@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @RolesAllowed("ADMIN") @interface AdminOnly {} @GraphQLApi class Api { @Query @AdminOnly String a() { return null; } }'
        "an inherited rule of an overridden method"    | ['Query.a = app.Api#a() @Secured["ADMIN"]']                              | 'interface Base { @Secured("ADMIN") String a(); } @GraphQLApi @Secured("USER") class Api implements Base { @Query public String a() { return null; } }'
        "an inherited rule of a superclass"            | ['Query.a = app.Api#a() @Secured["ADMIN"]']                              | '@Secured("ADMIN") class Base { } @GraphQLApi class Api extends Base { @Query String a() { return null; } }'
        "the executor of the class"                    | ['Query.a = app.Api#a() @ExecuteOn("io")']                               | '@GraphQLApi @ExecuteOn("io") class Api { @Query String a() { return null; } }'
        "the text of an expression"                    | ["Query.a = app.Api#a() @ExecuteOn(\"#{ 'io' }\")"]                      | '@GraphQLApi class Api { @Query @ExecuteOn("#{ \'io\' }") String a() { return null; } }'
        "the executor of an annotation"                | ['Query.a = app.Api#a() @ExecuteOn("io")']                               | '@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @ExecuteOn("io") @interface Slow {} @GraphQLApi class Api { @Query @Slow String a() { return null; } }'
        "the class of the bean of a default method"    | ['Query.a = app.Api#a() @Secured["ADMIN"]']                              | 'interface Base { @Query @Secured("ADMIN") default String a() { return null; } } @GraphQLApi class Api implements Base { }'
        "the erased types of an inherited method"      | ["Query.a = app.Api#a(java.lang.Object, java.util.List)"]                | 'abstract class Base<T> { @Query String a(T of, List<T> all) { return null; } } @GraphQLApi class Api extends Base<String> { }'
        "both fields of a method"                      | ["Book.a = app.Api#a(app.Book)", "Query.a = app.Api#a(app.Book)"]        | '@Introspected class Book { public Book(String b) { } public String getB() { return null; } } @GraphQLApi class Api { @Query @Field String a(@Source Book book) { return null; } }'
    }

    void "rules that differ have lines that differ: #first and #second"() {
        expect:
        lines(compile(IMPORTS + "@GraphQLApi class Api { @Query $first String a() { return null; } }")) !=
                lines(compile(IMPORTS + "@GraphQLApi class Api { @Query $second String a() { return null; } }"))

        where:
        first                                    | second
        '@RolesAllowed("A, B")'                  | '@RolesAllowed({"A", "B"})'
        '@Secured("A, B")'                       | '@Secured({"A", "B"})'
        '@RolesAllowed("A\\", \\"B")'            | '@RolesAllowed({"A", "B"})'
        '@RolesAllowed("A\\\\\\", \\"B")'        | '@RolesAllowed({"A\\\\", "B"})'
        '@RolesAllowed("")'                      | '@RolesAllowed({})'
        '@RolesAllowed("A\\nB")'                 | '@RolesAllowed("A\\\\nB")'
        '@RolesAllowed("\\uD800")'               | '@RolesAllowed("?")'
        '@RolesAllowed("A] @ExecuteOn(io")'      | '@RolesAllowed("A") @ExecuteOn("io")'
        '@ExecuteOn("io) @ExecuteOn(io")'        | '@ExecuteOn("io")'
        '@ExecuteOn("a\\rb")'                    | '@ExecuteOn("a\\\\rb")'
    }

    void "a value with characters that end a line, or that no one sees, has them escaped in its one line: #annotation"() {
        given:
        // the text of a Java literal, with the characters that Java can have in one as they are
        String value = '\\"q\\" b\\\\ n\\n r\\r t\\t f\\f nul\\0 nel\u0085 ls\u2028 ps\u2029 nbsp\u00a0 zw\u200b rtl\u202e tag\udb40\udc41 é 日本 \ud83d\ude00'
        String text = '\\"q\\" b\\\\ n\\n r\\r t\\t f\\u000c nul\\u0000 nel\\u0085 ls\\u2028 ps\\u2029 nbsp\\u00a0 zw\\u200b rtl\\u202e tag\\udb40\\udc41 é 日本 \ud83d\ude00'

        when:
        String list = Files.readString(compile(IMPORTS + "@GraphQLApi class Api { @Query ${annotation.replace("VALUE", value)} String a() { return null; } }")
                .resolve(ModuleWriter.resolvers("test")))

        then:
        list == "Query.a = app.Api#a() ${line.replace("VALUE", text)}\n"

        where:
        annotation                       | line
        '@RolesAllowed("VALUE")'         | '@RolesAllowed["VALUE"]'
        '@Secured({"A", "VALUE"})'       | '@Secured["A", "VALUE"]'
        '@ExecuteOn("VALUE")'            | '@ExecuteOn("VALUE")'
        '@ExecuteOn("#{ \'VALUE\' }")'   | '@ExecuteOn("#{ \'VALUE\' }")'
    }

    void "a name that is none of Java is quoted, and the values of Groovy are those of Java"() {
        given:
        String source = IMPORTS + """
            @GraphQLApi
            class Api {
                @Query("a")
                @RolesAllowed(["A, B", "C\\nD", 'É\\u2028'])
                @ExecuteOn("i\\ro")
                String "a() = app.Api#b\\n"(String of) { return null; }
            }
            """

        expect:
        Files.readString(compileGroovy(source, "type Query { a(of: String): String }").resolve(ModuleWriter.resolvers("test"))) ==
                'Query.a = app.Api#"a() = app.Api#b\\n"(java.lang.String) @RolesAllowed["A, B", "C\\nD", "É\\u2028"] @ExecuteOn("i\\ro")\n'
    }

    void "the encoding of the sources does not change a byte"() {
        given:
        // the escapes are those of Java, so that the source has only ASCII characters
        String source = IMPORTS + '@GraphQLApi class Api { @Query @RolesAllowed("\\u00c9diteur \\u65e5\\u672c") String a() { return null; } }'

        when:
        List<byte[]> lists = ["US-ASCII", "ISO-8859-1", "UTF-8", "UTF-16"].collect {
            Files.readAllBytes(compile(source, null, "test", null, it).resolve(ModuleWriter.resolvers("test")))
        }

        then:
        lists.every { it == 'Query.a = app.Api#a() @RolesAllowed["Éditeur 日本"]\n'.getBytes(StandardCharsets.UTF_8) }
    }

    void "an expression that a bean inherits from a class of a library fails the build"() {
        given:
        Path library = compile(IMPORTS.replace("package app;", "package library;") + '@Secured("#{ 1 == 1 }") public class Sources { }', null, "library")

        when:
        compile(IMPORTS + '@GraphQLApi class Api extends library.Sources { @Query String a() { return null; } }', null, "application", library)

        then:
        def e = thrown(AssertionError)
        e.message.contains("The @Secured rule of a resolver method is an expression, which resolver methods do not support.")
    }

    void "a line has the root type that the schema names"() {
        expect:
        lines(compile(IMPORTS + '@GraphQLApi class Api { @Query String a() { return null; } }', "schema { query: Root } type Root { a: String }")) ==
                ["Root.a = app.Api#a()"]
    }

    void "a module does not repeat the resolver methods of a dependency, and one without any has no file"() {
        given:
        Path library = compile(IMPORTS + '@GraphQLApi class LibraryApi { @Query String a() { return null; } }', null, "library")

        when:
        Path application = compile(IMPORTS + '@GraphQLApi class Api { @Query String b() { return null; } }', null, "application", library)

        then:
        lines(library, "library") == ["Query.a = app.LibraryApi#a()"]
        lines(application, "application") == ["Query.b = app.Api#b()"]

        when:
        Path empty = compile(IMPORTS + '@GraphQLApi class EmptyApi { }', null, "empty", library)

        then:
        !Files.exists(empty.resolve(ModuleWriter.resolvers("empty")))
    }

    private static List<String> lines(Path classes, String module = "test") {
        return Files.readAllLines(classes.resolve(ModuleWriter.resolvers(module)))
    }

    /**
     * @return the source with the arrays and strings of annotations as Java writes them
     */
    private static String java(String source) {
        return source.replaceAll(/\(\["(\w+)", ["'](.+)["']\]\)/, '({"$1", "$2"})')
    }

    /**
     * Compiles a module with javac.
     *
     * @param schema   its SDL, or null if it is code-first
     * @param library  the classes of a module that it depends on, or null
     * @param encoding the encoding of the source
     * @return the directory of its classes
     */
    private Path compile(String source, String schema = null, String module = "test", Path library = null, String encoding = "UTF-8") {
        Path project = Files.createTempDirectory(dir, module)
        Path file = Files.writeString(project.resolve("Sources.java"), source, Charset.forName(encoding))
        Path classes = Files.createDirectory(project.resolve("classes"))
        List<String> arguments = ["-d", classes.toString(), "-parameters", "-proc:full", "-encoding", encoding,
                                  "-classpath", ([library, System.getProperty("java.class.path")] - null).join(File.pathSeparator),
                                  "-A" + ModuleWriter.MODULE_OPTION + "=" + module]
        if (schema == null) {
            arguments << "-A" + SchemaFiles.MODE_OPTION + "=" + SchemaFiles.CODE_FIRST
        } else {
            arguments << "-A" + GraphQLApiVisitor.SCHEMA_DIR_OPTION + "=" + schemaDir(project, schema)
        }
        ByteArrayOutputStream errors = new ByteArrayOutputStream()
        int result = ToolProvider.systemJavaCompiler.run(null, errors, errors, (arguments + file.toString())*.toString() as String[])
        assert result == 0: errors
        return classes
    }

    private Path compileGroovy(String source, String schema) {
        Path project = Files.createTempDirectory(dir, "groovy")
        System.setProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION, schemaDir(project, schema).toString())
        System.setProperty(ModuleWriter.MODULE_OPTION, "test")
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = Files.createDirectory(project.resolve("classes")).toFile()
        CompilationUnit unit = new CompilationUnit(configuration, null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource("Sources.groovy", source)
        unit.compile()
        return configuration.targetDirectory.toPath()
    }

    private static Path schemaDir(Path project, String schema) {
        Path directory = Files.createDirectory(project.resolve("graphql"))
        Files.writeString(directory.resolve("schema.graphqls"), schema)
        return directory
    }
}
