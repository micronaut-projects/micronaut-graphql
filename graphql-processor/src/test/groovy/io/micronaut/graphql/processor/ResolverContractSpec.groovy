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
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import spock.lang.TempDir

import javax.tools.Diagnostic
import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Resolver contracts: interfaces with the annotations of the resolver methods, which the
 * {@code @GraphQLApi} class that implements them does not repeat, and classes that use none.
 */
class ResolverContractSpec extends AbstractTypeElementSpec {

    static final String HEAD = '''
        package test;
        import io.micronaut.core.annotation.Introspected;
        import io.micronaut.graphql.annotation.*;
        import org.jspecify.annotations.Nullable;
        import java.util.*;

        @Introspected record Book(String id, String title) {}
        '''

    static final String BOOKS = 'type Query { books(first: Int): [Book!]! }\ntype Book { id: ID! title: String! }\n'
    static final String TRANSFER = 'type Query { transfer(from: ID!, to: ID!): String! }'
    static final String TRANSFER_CONTRACT = '@Query String transfer(@Argument("from") String source, @Argument("to") String target);'

    @TempDir
    Path tempDir

    /**
     * The parser of the last compilation, whose diagnostics hold its warnings.
     */
    private JavaParser lastParser

    void "a contract gives its implementation the annotations of its methods and their parameters"() {
        expect:
        execute('''
            type Query { books(first: Int): [Book!]!  book(id: ID!): Book  tenant: String! alias: String! own: String! inherited: String! }
            type Mutation { addBook(title: String!): Book! }
            type Book { id: ID! title: String! shout(upper: Boolean): String! batched: String! }
            ''', '''
            @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME) @Query @interface Lookup {}
            interface ById<T> {
                @Query @Nullable T book(String id);
                @Query String inherited();
            }
            interface Contract extends ById<Book> {
                @Query List<Book> books(@Argument("first") @Nullable Integer limit);
                @Query String tenant(@ContextValue("tenant") @Nullable String value);
                @Mutation Book addBook(String title);
                @Field String shout(@Source Book book, @Nullable Boolean upper);
                @Field @Batched List<String> batched(@Source List<Book> books);
                @GraphQLQuery("alias") default String other() { return "default"; }
                @Lookup default String own() { return "default"; }
                @Override String inherited();
            }
            @GraphQLApi class Api implements Contract {
                public Book book(String id) { return new Book(id, "byId"); }
                public List<Book> books(@Nullable Integer limit) { return List.of(new Book("1", "limit=" + limit)); }
                public String tenant(@Nullable String value) { return "tenant=" + value; }
                public Book addBook(String title) { return new Book("2", title); }
                public String shout(Book book, @Nullable Boolean upper) { return book.title() + upper; }
                public List<String> batched(List<Book> books) { return books.stream().map(b -> "batched " + b.title()).toList(); }
                public String own() { return "own"; }
                public String inherited() { return "inherited"; }
            }
            ''', '{ books(first: 3) { shout(upper: true) batched } book(id: "7") { title } tenant alias own inherited }') == [
                books: [[shout: 'limit=3true', batched: 'batched limit=3']], book: [title: 'byId'], tenant: 'tenant=null',
                alias: 'default', own: 'own', inherited: 'inherited']
    }

    // javac sees what these implement in Java, and not in the stubs of kapt: see KotlinHiddenContractSpec
    void "a contract with a type variable in a type argument binds, and an overload takes nothing"() {
        expect:
        execute('''
            type Query { list(ids: [String!]!): String! set(ids: [String!]!): String! nested(ids: [[String!]!]!): String!
                         labels: String! shelves: String! }
            ''', '''
            interface Contract<T, S> {
                @Query String list(@Argument("ids") List<T> ids);
                @Query String set(@Argument("ids") Set<T> ids);
                @Query String nested(@Argument("ids") List<List<T>> ids);
                @Query String labels(@ContextValue("labels") @Nullable Map<String, T> labels);
                @Query String shelves(@ContextValue("shelves") @Nullable List<S> shelves);
            }
            class Shelf {}
            @GraphQLApi class Api implements Contract<String, Shelf> {
                public String list(List<String> ids) { return String.join(",", ids); }
                public String list(Integer ids) { return "overload"; }
                public String set(Set<String> ids) { return String.join(",", ids); }
                public String nested(List<List<String>> ids) { return ids.toString(); }
                public String labels(Map<String, String> labels) { return "labels=" + labels; }
                public String shelves(List<Shelf> shelves) { return "shelves=" + shelves; }
            }
            ''', '{ list(ids: ["a", "b"]) set(ids: ["c"]) nested(ids: [["d"]]) labels shelves }') == [
                list: 'a,b', set: 'c', nested: '[[d]]', labels: 'labels=null', shelves: 'shelves=null']
    }

    void "a contract describes the schema of its implementation, and that of no other class"() {
        expect:
        sdl('''
            interface Node { @GraphQLId String getKey(); }
            interface Contract {
                @Query("next") @GraphQLId @GraphQLDescription("The next key.") @GraphQLDeprecated("Use keys.")
                @GraphQLDirective("@tag(name: \\"a\\")") @GraphQLDirective("@tag(name: \\"b\\")")
                String nextKey(@GraphQLId @Argument(value = "after", defaultValue = "\\"1\\"") String id);
            }
            @Introspected record User(String key) implements Node { public String getKey() { return key; } }
            @GraphQLDirectiveDefinition("directive @tag(name: String!) repeatable on FIELD_DEFINITION")
            @GraphQLApi class Api implements Contract {
                public String nextKey(String id) { return id; }
                @Query public User user() { return new User("1"); }
            }
            ''').with {
                contains('next(after: ID = "1"): ID @deprecated(reason: "Use keys.") @tag(name: "a") @tag(name: "b")')
                        && contains('"The next key."') && contains('key: String\n')
            }
    }

    void "a class between the contract and the bean implements it: #why"() {
        expect:
        execute(BOOKS, """
            interface Contract { @Query List<Book> books(@Argument("first") @Nullable Integer limit); }
            $classes
            """, '{ books(first: 2) { title } }') == [books: [[title: 'Dune 2']]]

        where:
        why                                 | classes
        'an abstract class'                 | "abstract class Base implements Contract { $DUNE } @GraphQLApi class Api extends Base {}"
        'one that knows nothing of it'      | "class Base { $DUNE } @GraphQLApi class Api extends Base implements Contract {}"
        'an abstract class without the method' | "abstract class Base implements Contract {} @GraphQLApi class Api extends Base { $DUNE }"
    }

    static final String DUNE = 'public List<Book> books(@Nullable Integer limit) { return List.of(new Book("1", "Dune " + limit)); }'

    void "a method with an annotation of its own takes none of the contract: #own"() {
        expect:
        sdl("""
            interface Contract { @Query("contract") @GraphQLDescription("The contract.") String hello(@Argument("n") String z); }
            @GraphQLApi class Api implements Contract {
                $own { return z; }
                @Query public String other() { return ""; }
            }
            """).replaceAll('(?s).*?(type Query .*)', '$1').replaceAll('\\s+', ' ').trim() == schema

        where:
        own                                                    | schema
        '@Query public String hello(String z)'                 | 'type Query { hello(z: String): String other: String }'
        '@GraphQLQuery("two") public String hello(String z)'   | 'type Query { other: String two(z: String): String }'
        '@Mutation public String hello(String z)'              | 'type Query { other: String } type Mutation { hello(z: String): String }'
        'public String hello(@Argument("mine") String z)'      | 'type Query { other: String }'
        '@GraphQLDescription("Mine.") public String hello(String z)' | 'type Query { other: String }'
    }

    void "a method with annotations that make it no resolver warns that it takes nothing: #own"() {
        when:
        sdl("""
            interface Contract { @Query String hello(@Argument("n") String z); }
            @GraphQLApi class Api implements Contract {
                $own { return z; }
                @Query public String other() { return ""; }
            }
            """)

        then:
        warnings().findAll { it.contains('test.Contract') } == [
                'test.Api.hello takes nothing from test.Contract.hello, as none of its annotations makes it a resolver method.'
                        + ' Repeat the annotations of this library that the latter and its parameters have']

        where:
        own << ['public String hello(@Argument("mine") String z)',
                '@GraphQLDescription("Mine.") public String hello(String z)']
    }

    void "an interface that overrides a resolver method with such annotations warns: #why"() {
        when:
        sdl("""
            interface Contract { @Query String hello(@Argument("n") String z); }
            interface Child extends Contract { @Override $declaration }
            @GraphQLApi class Api implements Child { $implementation
                @Query public String other() { return ""; }
            }
            """)

        then:
        warnings().findAll { it.contains('test.Contract') } == [
                'test.Child.hello takes nothing from test.Contract.hello, as none of its annotations makes it a resolver method.'
                        + ' Repeat the annotations of this library that the latter and its parameters have']

        where:
        why                    | declaration                                                       | implementation
        'implemented'          | '@GraphQLDescription("Child.") String hello(String z);'           | 'public String hello(String z) { return z; }'
        'inherited as default' | 'default String hello(@Argument("child") String z) { return z; }' | ''
    }

    void "no warning for a method that takes its contract, decides itself or is left to a bean superclass: #why"() {
        when:
        sdl("""
            interface Contract { @Query String hello(); }
            $types
            """)

        then:
        warnings().every { !it.contains('takes nothing') }

        where:
        why          | types
        'taken'      | '@GraphQLApi class Api implements Contract { public String hello() { return ""; } }'
        'its own'    | '@GraphQLApi class Api implements Contract { @Query @GraphQLDescription("A.") public String hello() { return ""; } }'
        'superclass' | '@GraphQLApi class A implements Contract { public String hello() { return ""; } } @GraphQLApi class Api extends A { @Override @GraphQLDescription("A.") public String hello() { return ""; } }'
    }

    void "a method takes no annotations from a superclass: #own"() {
        expect:
        sdl("""
            $base { @Query("one") public String hello(@Argument("n") String z) { return "one"; } }
            @GraphQLApi class Api extends Base {
                @Override $own public String hello(String z) { return z; }
                @Query public String other() { return ""; }
            }
            """).replaceAll('(?s).*?(type Query .*)', '$1').replaceAll('\\s+', ' ').trim() == schema

        where:
        base                     | own                    | schema
        'class Base'             | ''                     | 'type Query { other: String }'
        'class Base'             | '@Query'               | 'type Query { hello(z: String): String other: String }'
        'class Base'             | '@GraphQLQuery("two")' | 'type Query { other: String two(z: String): String }'
        '@GraphQLApi class Base' | ''                     | 'type Query { one(n: String): String other: String }'
        '@GraphQLApi class Base' | '@Query'               | 'type Query { hello(z: String): String one(n: String): String other: String }'
        '@GraphQLApi class Base' | '@Query("two")'        | 'type Query { one(n: String): String other: String two(z: String): String }'
        '@GraphQLApi class Base' | '@Mutation'            | 'type Query { one(n: String): String other: String } type Mutation { hello(z: String): String }'
    }

    void "an override without annotations hides the resolver method of a superclass that is no bean from a schema file"() {
        expect:
        execute('type Query { other: String }', '''
            class Base { @Query public String hello() { return "base"; } }
            @GraphQLApi class Api extends Base {
                @Override public String hello() { return "api"; }
                @Query public String other() { return "other"; }
            }
            ''', '{ other }') == [other: 'other']
    }

    void "a bean that extends another bean leaves the resolver method to it: #why"() {
        expect:
        execute('type Query { hello: String! }', "$types class B extends A { @Override public String hello() { return \"b\"; } }", '{ hello }') == [hello: 'a']

        where:
        why                               | types
        'the method of its superclass'    | 'abstract class Base { @Query public String hello() { return "a"; } } @GraphQLApi class A extends Base {} @GraphQLApi'
        'a default method of a contract'  | 'interface Base { @Query default String hello() { return "a"; } } @GraphQLApi class A implements Base {} @GraphQLApi'
        'the implementation of a contract' | 'interface Base { @Query String hello(); } @GraphQLApi class A implements Base { public String hello() { return "a"; } } @GraphQLApi'
    }

    void "a bean leaves the resolver method that it inherits from another bean to it"() {
        expect:
        execute('type Query { hello: String }', '''
            interface Contract { @Query String hello(); }
            @GraphQLApi class A implements Contract { public String hello() { return "a"; } }
            @GraphQLApi class B extends A {}
            ''', '{ hello }') == [hello: 'a']
    }

    void "an abstract @GraphQLApi class that Micronaut implements is a bean"() {
        expect:
        execute('type Query { book: Book! contract: Book! } type Book { id: ID! title: String! }', '''
            @Introspected record Row(String id, String title) {}
            interface Contract { @Query Book contract(); }
            @GraphQLApi abstract class Api implements Contract {
                @Query public Book book() { return map(new Row("1", "Dune")); }
                public Book contract() { return map(new Row("2", "Emma")); }
                @io.micronaut.context.annotation.Mapper abstract Book map(Row row);
            }
            ''', '{ book { title } contract { title } }') == [book: [title: 'Dune'], contract: [title: 'Emma']]
    }

    void "two contracts of one method fail the build, unless one extends the other or the class decides"() {
        when:
        String contracts = '''
            interface First { @Query("one") String name(@Argument("a") String value); }
            interface Second { @Query("one") String name(@Argument("a") String value); }
            interface Child extends First { @Override @Query("child") String name(@Argument("c") String value); }
            interface Plain { String name(String value); }
            '''
        String message = failure('type Query { one(a: String): String! }', contracts
                + '@GraphQLApi class Api implements First, Second { public String name(String value) { return value; } }')

        then:
        message.contains('test.First and test.Second both declare the resolver method name of test.Api')
        !message.contains('No resolver method')

        and:
        execute('type Query { child(c: String!): String! }', contracts
                + '@GraphQLApi class Api implements First, Child, Plain { public String name(String value) { return value; } }',
                '{ child(c: "x") }') == [child: 'x']
        execute('type Query { own(value: String!): String! }', contracts
                + '@GraphQLApi class Api implements First, Second { @Query("own") public String name(String value) { return value; } }',
                '{ own(value: "x") }') == [own: 'x']
    }

    void "a parameter with the name of another argument than its own fails the build"() {
        when:
        String message = failure(TRANSFER, """
            interface Contract { $TRANSFER_CONTRACT }
            @GraphQLApi class Api implements Contract { public String transfer(String to, String from) { return from + to; } }
            """)

        then:
        message.contains('The parameter to of test.Api.transfer gets the argument from of test.Contract')
        message.contains('The parameter from of test.Api.transfer gets the argument to of test.Contract')
        !message.contains('No resolver method')
    }

    void "a parameter with the name that @GraphQLName gives another argument fails the build"() {
        expect:
        failure(TRANSFER, '''
            interface Contract { @Query String transfer(@GraphQLName("from") String source, @GraphQLName("to") String target); }
            @GraphQLApi class Api implements Contract { public String transfer(String to, String from) { return from + to; } }
            ''').contains('The parameter to of test.Api.transfer gets the argument from of test.Contract')
    }

    void "a parameter takes the argument of its position if #why"() {
        expect:
        execute(TRANSFER, """
            interface Contract { $TRANSFER_CONTRACT }
            interface Crossed { @Query String transfer(@Argument("from") String to, @Argument("to") String from); }
            interface Unnamed { @Query String transfer(String from, String to); }
            interface Renamed { @Query String transfer(@GraphQLName("from") String to, @GraphQLName("to") String from); }
            @GraphQLApi class Api $api { return "from " + $values; } }
            """, '{ transfer(from: "a", to: "b") }') == [transfer: 'from a to b']

        where:
        why                                 | api                                                                                                   | values
        'its name is that of the argument'  | 'implements Contract { public String transfer(String from, String to)'                                | 'from + " to " + to'
        'its name is that of no argument'   | 'implements Contract { public String transfer(String a, String b)'                                    | 'a + " to " + b'
        'the contract has the same names'   | 'implements Crossed { public String transfer(String to, String from)'                                 | 'to + " to " + from'
        '@GraphQLName has the same names'   | 'implements Renamed { public String transfer(String to, String from)'                                 | 'to + " to " + from'
        'the class uses no contract'        | 'implements Contract { @Query public String transfer(@Argument("from") String to, @Argument("to") String from)' | 'to + " to " + from'
        'the contract names no argument, so the class does' | 'implements Unnamed { public String transfer(String to, String from)'                 | 'from + " to " + to'
    }

    void "a contract from a library binds, compiled #why the names of its parameters"() {
        given:
        Path library = Files.createDirectories(tempDir.resolve('library'))
        Path source = tempDir.resolve('Contract.java')
        Files.writeString(source, """
            package library;
            import io.micronaut.graphql.annotation.*;
            public interface Contract<T> { @Query String transfer(@Argument("from") T source, @Argument("to") T target); }
            """)
        String classPath = System.getProperty('java.class.path')
        assert ToolProvider.systemJavaCompiler.run(null, null, null, *options, '-proc:none', '-cp', classPath, '-d', library.toString(), source.toString()) == 0
        System.setProperty('java.class.path', classPath + File.pathSeparator + library)

        expect:
        failure(TRANSFER, """
            @GraphQLApi class Api implements library.Contract<String> { public String transfer(String a, String b) { return a + b; } }
            """) == ''
        // without the names it is not known whether the contract has the same ones
        failure(TRANSFER, """
            @GraphQLApi class Api implements library.Contract<String> { public String transfer(String to, String from) { return from + to; } }
            """).contains('gets the argument from of library.Contract') == !options.empty

        cleanup:
        System.setProperty('java.class.path', classPath)

        where:
        why       | options
        'with'    | ['-parameters']
        'without' | []
    }

    void "a resolver method with other parameters than in the contract fails the build: #change"() {
        given:
        String source = """
            interface Contract { @Query String search($declared); }
            @GraphQLApi class Api implements Contract { public String search(String text) { return text; } }
            """

        when:
        String message = failure("type Query { search($arguments): String }", source)

        then: "what is wrong comes before the field that is left without a resolver"
        message.contains("No method of test.Api takes the annotations of String search($signature) of test.Contract:"
                + " its search(String text) has other parameters")
        message.indexOf('takes the annotations') < message.indexOf('No resolver method resolves the field Query.search')

        where:
        change                  | declared                             | arguments                     | signature
        'an argument added'     | 'String text, @Nullable String note' | 'text: String!, note: String' | 'String text, String note'
        'another argument type' | 'Integer text'                       | 'text: Int!'                  | 'Integer text'
    }

    void "a type argument of a contract is named in the message"() {
        expect:
        failure('type Query { search(text: Int!): String }', """
            interface Contract<T> { @Query String search(T text); }
            interface Numbers extends Contract<Integer> {}
            @GraphQLApi class Api implements Numbers { public String search(String text) { return text; } }
            """).contains("No method of test.Api takes the annotations of String search(Integer text) of test.Contract:")
    }

    void "types with the same simple name are named in full"() {
        expect:
        failure('type Query { c(date: String!): String }', """
            interface Contract { @Query String c(java.util.Date date); }
            @GraphQLApi class Api implements Contract { public String c(java.sql.Date date) { return ""; } }
            """).contains("takes the annotations of String c(java.util.Date date) of test.Contract: its c(java.sql.Date date)")
    }

    void "the compiler says what is not implemented when the processor finds nothing"() {
        when:
        String message = failure('', """
            interface Contract { @Query List<Book> list(String id, @Nullable String note); }
            @GraphQLApi class Api implements Contract {
                public List<Book> list(String id) { return null; }
                @Query public String other() { return ""; }
            }
            """)

        then:
        message.contains('does not override abstract method list(')
        !message.contains('takes the annotations')
    }

    void "a contract method that is implemented is not reported: #why"() {
        when: "the build fails for another field"
        String message = failure('type Query { find(id: String!): String other: String }', source)

        then:
        message.contains('No resolver method resolves the field Query.other')
        !message.contains('takes the annotations')

        where:
        why                                   | source
        'generic interface'                   | 'interface Contract<T> { @Query String find(T id); } @GraphQLApi class Api implements Contract<String> { public String find(String id) { return id; } public String find(int id) { return ""; } }'
        'from a base class'                   | 'interface Contract { @Query String find(String id); } class Base { public String find(String id) { return id; } } @GraphQLApi class Api extends Base implements Contract { public String find(int id) { return ""; } }'
        'from a generic base class'           | 'interface Contract { @Query String find(String id); } class Base<T> { public String find(T id) { return ""; } } @GraphQLApi class Api extends Base<String> implements Contract { public String find(int id) { return ""; } }'
        'by a default method of an interface' | 'interface Contract { @Query String find(String id); } interface Sub extends Contract { @Override default String find(String id) { return id; } } @GraphQLApi class Api implements Contract, Sub { public String find(int id) { return ""; } }'
        'an abstract class, which need not'   | 'interface Contract { @Query String find(String id); } @GraphQLApi abstract class Base implements Contract { public String find(int id) { return ""; } } @GraphQLApi class Api { @Query public String find(String id) { return id; } }'
    }

    void "an access annotation of a contract that does not apply to the implementation fails the build"() {
        expect:
        failure('type Query { secret: String! }', '''
            interface Contract { @Query @jakarta.annotation.security.DenyAll String secret(); }
            @GraphQLApi class Api implements Contract { public String secret() { return ""; } }
            ''').contains('The access annotation of test.Contract.secret, which the resolver method overrides, does not apply to it')
    }

    void "@GraphQLError of a contract does not apply to its implementation"() {
        expect:
        run(BOOKS, '''
            interface Contract {
                @GraphQLError graphql.GraphQLError handle(IllegalStateException e);
            }
            @GraphQLApi class Api implements Contract {
                @Query public List<Book> books(@Nullable Integer first) { throw new IllegalStateException("boom"); }
                public graphql.GraphQLError handle(IllegalStateException e) {
                    return graphql.GraphqlErrorBuilder.newError().message("handled " + e.getMessage()).build();
                }
            }
            ''', '{ books { title } }').errors*.message.every { !it.contains('handled') }
    }

    void "a class that is no @GraphQLApi class takes nothing"() {
        expect:
        failure('type Query { hello: String }', '''
            interface Contract { @Query String hello(); }
            @jakarta.inject.Singleton class Service implements Contract { public String hello() { return ""; } }
            @GraphQLApi class Api { @Query public String hello() { return ""; } }
            ''') == ''
    }

    private List<String> warnings() {
        return lastParser.diagnosticCollector.diagnostics
                .findAll { it.kind == Diagnostic.Kind.WARNING || it.kind == Diagnostic.Kind.MANDATORY_WARNING }
                .collect { it.getMessage(Locale.ROOT) }
    }

    private String sdl(String source) {
        return Files.readString(compile(Files.createTempDirectory(tempDir, "graphql"), HEAD + source)
                .resolve('META-INF/micronaut/graphql/generated/test/schema.graphqls'))
    }

    /**
     * @return the message that the compilation fails with, or an empty string
     */
    private String failure(String schema, String source) {
        Path schemaDir = Files.createTempDirectory(tempDir, "graphql")
        if (schema) {
            Files.writeString(schemaDir.resolve("schema.graphqls"), schema)
        }
        try {
            compile(schemaDir, HEAD + source)
            return ''
        } catch (RuntimeException e) {
            return e.message
        }
    }

    private Map execute(String schema, String source, String query) {
        def result = run(schema, source, query)
        assert result.errors.empty
        return result.getData()
    }

    private def run(String schema, String source, String query) {
        Path schemaDir = Files.createTempDirectory(tempDir, "graphql")
        if (schema) {
            Files.writeString(schemaDir.resolve("schema.graphqls"), schema)
        }
        Path classes = compile(schemaDir, HEAD + source)
        def loader = new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).start()
        try {
            return context.getBean(GraphQLExecutor)
                    .execute(GraphQLRequest.builder(query).build())
                    .toCompletableFuture()
                    .get(10, TimeUnit.SECONDS)
        } finally {
            context.close()
        }
    }

    private Path compile(Path schemaDir, String source) {
        Path output = Files.createTempDirectory(tempDir, "classes")
        String dir = schemaDir.toString()
        lastParser = new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> options = new LinkedHashSet<>(super.getCompilerOptions())
                options << "-A${GraphQLApiVisitor.SCHEMA_DIR_OPTION}=${dir}".toString()
                options << "-Amicronaut.graphql.module=test"
                if (!schemaDir.toFile().list()) {
                    options << "-Amicronaut.graphql.schema.mode=code-first"
                }
                return options
            }
        }
        lastParser.withCloseable { parser ->
            for (JavaFileObject file : parser.generate('test.Api', source)) {
                String path = file.toUri().path.replaceFirst('^/[A-Z_]+/', '')
                InputStream content
                try {
                    content = file.openInputStream()
                } catch (FileNotFoundException ignored) {
                    // a file that was opened for writing but not written
                    continue
                }
                Path target = output.resolve(path)
                Files.createDirectories(target.parent)
                content.withCloseable { Files.copy(it, target) }
            }
        }
        return output
    }
}
