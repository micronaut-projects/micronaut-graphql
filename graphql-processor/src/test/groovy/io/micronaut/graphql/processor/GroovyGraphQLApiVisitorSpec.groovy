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

import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.type.Argument
import io.micronaut.graphql.annotation.Field
import io.micronaut.inject.BeanDefinition
import io.micronaut.json.JsonMapper
import jakarta.annotation.security.RolesAllowed
import org.codehaus.groovy.control.CompilationUnit
import org.codehaus.groovy.control.CompilerConfiguration
import org.codehaus.groovy.control.MultipleCompilationErrorsException
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

class GroovyGraphQLApiVisitorSpec extends AbstractBeanDefinitionSpec {

    @TempDir
    Path schemaDir

    void setup() {
        System.setProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION, schemaDir.toString())
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { books: [Book!]! }
            type Book { title: String! summary: String! }
            ''')
    }

    void cleanup() {
        System.clearProperty(GraphQLApiVisitor.SCHEMA_DIR_OPTION)
        System.clearProperty(SchemaFiles.MODE_OPTION)
    }

    void "the Groovydoc of a code-first module describes its schema only when the compiler keeps it: #groovydoc"() {
        given:
        System.setProperty(SchemaFiles.MODE_OPTION, SchemaFiles.CODE_FIRST)

        when: "the resolver is compiled to a directory, where the generated schema is written"
        Path classes = Files.createDirectory(schemaDir.resolve("classes"))
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = classes.toFile()
        if (groovydoc) {
            configuration.optimizationOptions.put(CompilerConfiguration.GROOVYDOC, true)
        }
        CompilationUnit unit = new CompilationUnit(configuration, null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource("GroovyApi.groovy", '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            /**
             * A published book.
             */
            @Introspected
            class Book {
                /** The title of the book. */
                String title
            }

            @GraphQLApi
            class GroovyApi {
                /**
                 * Lists the books, at most {@code first}.
                 *
                 * @param first the number of books
                 */
                @Query
                List<Book> books(Integer first) { [] }
            }
            ''')
        unit.compile()
        Path file = Files.walk(classes).toList().find { it.toString().endsWith("schema.graphqls") && it.toString().contains("generated") }
        String sdl = Files.readString(file)

        then:
        sdl.contains('''type Query {
  "Lists the books, at most `first`."
  books(
    "the number of books"
    first: Int
  ): [Book]
}''') == groovydoc
        sdl.contains('''"A published book."
type Book {
  "The title of the book."
  title: String
}''') == groovydoc
        !groovydoc == !sdl.contains('"')

        where:
        groovydoc << [false, true]
    }

    void "the @param tags of the Groovydoc of a Groovy record describe the fields of its components, as of a Java record"() {
        given:
        System.setProperty(SchemaFiles.MODE_OPTION, SchemaFiles.CODE_FIRST)

        when:
        String sdl = generatedSchema('''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            /**
             * A published book.
             *
             * @param title the title of the book
             * @param pages the number of pages
             */
            @Introspected
            record Book(String title, Integer pages) {}

            /**
             * A filter of books.
             *
             * @param prefix the start of the titles
             */
            @Introspected
            record BookFilter(String prefix) {}

            /**
             * A magazine, whose comment is not that of its first component.
             *
             * @deprecated a reason of the record, not of its component
             */
            @Introspected
            record Magazine(@Deprecated String issue) {}

            /**
             * A shelf, a class whose properties have comments of their own.
             */
            @Introspected
            class Shelf {
                String name

                /** The number of books on the shelf. */
                Integer size
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                List<Book> books(BookFilter filter) { [] }

                @Query
                Magazine magazine() { null }

                @Query
                Shelf shelf() { null }
            }
            ''')

        then: "the comment of a record, which Groovy gives to the field of its first component too, describes the record alone"
        sdl.contains('''"A published book."
type Book {
  "the title of the book"
  title: String
  "the number of pages"
  pages: Int
}''')
        sdl.contains('''"A filter of books."
input BookFilterInput {
  "the start of the titles"
  prefix: String
}''')
        sdl.contains('''"A magazine, whose comment is not that of its first component."
type Magazine {
  issue: String @deprecated
}''')

        and: "a property of a Groovy class is described by its own comment alone"
        sdl.contains('''"A shelf, a class whose properties have comments of their own."
type Shelf {
  name: String
  "The number of books on the shelf."
  size: Int
}''')
    }

    void "a wildcard of a Groovy resolver is generated as its upper bound"() {
        given:
        System.setProperty(SchemaFiles.MODE_OPTION, SchemaFiles.CODE_FIRST)

        when:
        String sdl = generatedSchema('''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            enum Genre { FICTION, HISTORY }

            @Introspected
            class Shelf {
                String name
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                List<? extends Shelf> shelves(List<? extends Genre> genres, List<? extends Shelf> like) { [] }
            }
            ''')

        then:
        sdl.contains("shelves(genres: [Genre], like: [ShelfInput]): [Shelf]")
    }

    /**
     * @return the schema that the processor generates for the Groovy source, compiled with its Groovydoc
     */
    String generatedSchema(String source) {
        Path classes = Files.createDirectory(schemaDir.resolve("classes"))
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = classes.toFile()
        configuration.optimizationOptions.put(CompilerConfiguration.GROOVYDOC, true)
        CompilationUnit unit = new CompilationUnit(configuration, null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource("GroovyApi.groovy", source)
        unit.compile()
        Path file = Files.walk(classes).toList().find { it.toString().endsWith("schema.graphqls") && it.toString().contains("generated") }
        return Files.readString(file)
    }

    void "Groovy resolvers are bound to the schema"() {
        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                List<Book> books() { [] }

                @Field
                String summary(@Source Book book) { book.title }
            }
            ''')

        then:
        definition.getExecutableMethods().find { it.methodName == "summary" }.stringValue(Field, "type").get() == "Book"
    }

    void "an access annotation of a Groovy class that is only an input type fails the build"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { books(filter: BookFilter): String }
            input BookFilter { title: String }
            ''')

        when:
        buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import jakarta.annotation.security.RolesAllowed

            @Introspected
            class BookFilter {
                private String title

                String getTitle() { title }

                @RolesAllowed("ADMIN")
                void setTitle(String title) { this.title = title }
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                String books(BookFilter filter) { filter.title }
            }
            ''')

        then:
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains("The property title of test.BookFilter has an access annotation, which has no effect on the input field BookFilter.title")
    }

    void "an access annotation of a method that a Groovy resolver method overrides, and does not inherit, fails the build: #annotation"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), "type Query { audit: String }")

        when:
        buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.graphql.annotation.*
            import io.micronaut.security.annotation.Secured
            import jakarta.annotation.security.RolesAllowed

            interface Audited {
                $annotation
                String audit()
            }

            @GraphQLApi
            class GroovyApi implements Audited {
                @Query
                String audit() { null }
            }
            """)

        then:
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains("The access annotation of test.Audited.audit, which the resolver method overrides, does not apply to it, as the annotation is not inherited.")

        where: "a method of a Groovy class inherits annotations only with @Override"
        annotation << ['@RolesAllowed("ADMIN")', '@Secured("ADMIN")']
    }

    void "an expression that a Groovy bean inherits fails the build"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), "type Query { audit: String }")

        when:
        buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.graphql.annotation.*
            import io.micronaut.security.annotation.Secured

            @Secured('#{ 1 == 1 }')
            $supertype

            @GraphQLApi
            class GroovyApi $clause Base {
                @Query
                String audit() { null }
            }
            """)

        then:
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains("The @Secured rule of a resolver method is an expression, which resolver methods do not support.")

        where:
        supertype            | clause
        "class Base { }"     | "extends"
        "interface Base { }" | "implements"
    }

    void "Groovy gives the property of a record the access annotation of its component, also when the record declares the accessor"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), "type Query { account: Account } type Account { id: String }")

        when:
        BeanIntrospection<?> introspection = buildBeanIntrospection('test.Account', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import jakarta.annotation.security.RolesAllowed

            @Introspected
            record Account(@RolesAllowed("ADMIN") String id) {
                String id() { this.id }
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                Account account() { null }
            }
            ''')

        then:
        introspection.getRequiredProperty("id", String).hasStereotype(RolesAllowed)
    }

    void "a Kotlin input class from a library that a Groovy resolver takes is registered for reflection on its constructors"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { shelf(filter: KotlinShelfInput): String }
            input KotlinShelfInput { prefix: String }
            ''')

        when: "the resolver is compiled to a directory, where the generated files are written"
        Path classes = Files.createDirectory(schemaDir.resolve("classes"))
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = classes.toFile()
        CompilationUnit unit = new CompilationUnit(configuration, null, new GroovyClassLoader(getClass().classLoader))
        unit.addSource("GroovyApi.groovy", '''
            package test

            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.processor.library.KotlinShelf

            @GraphQLApi
            class GroovyApi {
                @Query
                String shelf(KotlinShelf filter) { filter.prefix }
            }
            ''')
        unit.compile()
        Path file = Files.walk(classes).toList().find { it.toString().endsWith("reflect-config.json") }
        String config = file != null ? Files.readString(file) : null

        then: "the runtime looks up the synthetic constructor of a Kotlin class that applies its default arguments"
        config != null
        List<Map<String, Object>> entries = JsonMapper.createDefault().readValue(config, Argument.listOf(Argument.mapOf(String, Object)))
        def entry = entries.find { it.name == "io.micronaut.graphql.processor.library.KotlinShelf" }
        entry.allDeclaredConstructors == true
        entry.queryAllDeclaredConstructors == true
    }

    void "a parameter of a class compiled without the names of its parameters cannot name an argument of a Groovy module"() {
        given: "a class whose class file has no parameter names, as javac writes it without -parameters"
        Path library = Files.createDirectory(schemaDir.resolve("library"))
        Path source = library.resolve("Finder.java")
        Files.writeString(source, "package lib; public class Finder { @io.micronaut.graphql.annotation.Query"
                + " public String find(String title) { return title; } }")
        assert ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path"), source.toString()) == 0

        and:
        Files.writeString(schemaDir.resolve("schema.graphqls"), "type Query { find(title: String): String own(param0: String): String }")
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = Files.createDirectory(schemaDir.resolve("classes")).toFile()
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.addURL(library.toUri().toURL())
        CompilationUnit unit = new CompilationUnit(configuration, null, loader)
        unit.addSource("GroovyApi.groovy", '''
            package test

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            class GroovyApi extends lib.Finder {
                @Query
                String own(String param0) { param0 }
            }
            ''')

        when:
        unit.compile()

        then: "a parameter of the source can have the name that the compiler gives one without a name"
        def e = thrown(MultipleCompilationErrorsException)
        e.message.contains("Parameter 1 of lib.Finder.find has no name, as its class was compiled without the names of its parameters")
        !e.message.contains("own")
    }

    void "a class of a library that is renamed to a possible type of an interface is checked only in the package of the interface: #name"() {
        given: "a library whose implementation of the interface has no property for a field"
        Path library = Files.createDirectory(schemaDir.resolve("library"))
        Path node = Files.writeString(library.resolve("Node.java"), "package lib; public interface Node { String getId(); }")
        Path source = Files.writeString(library.resolve("BookImpl.java"), "package " + name.substring(0, name.lastIndexOf('.')) + ";"
                + " @io.micronaut.core.annotation.Introspected @io.micronaut.graphql.annotation.GraphQLName(\"Book\")"
                + " public class BookImpl implements lib.Node { public String getId() { return null; } }")
        assert ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path"), node.toString(), source.toString()) == 0

        and:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { search: [Node!]! }
            interface Node { id: ID! }
            type Book implements Node { id: ID! title: String! }
            ''')
        CompilerConfiguration configuration = new CompilerConfiguration()
        configuration.targetDirectory = Files.createDirectory(schemaDir.resolve("classes")).toFile()
        GroovyClassLoader loader = new GroovyClassLoader(getClass().classLoader)
        loader.addURL(library.toUri().toURL())
        CompilationUnit unit = new CompilationUnit(configuration, null, loader)
        unit.addSource("GroovyApi.groovy", '''
            package test

            import io.micronaut.graphql.annotation.*

            @GraphQLApi
            class GroovyApi {
                @Query
                List<lib.Node> search() { [] }
            }
            ''')

        when:
        String message = null
        try {
            unit.compile()
        } catch (MultipleCompilationErrorsException e) {
            message = e.message
        }

        then:
        checked ? message?.contains("No resolver method or property resolves the field Book.title: " + name + " has no property title") : message == null

        where:
        name                    | checked
        "lib.BookImpl"          | true
        "lib.internal.BookImpl" | false
    }

    void "a Groovy module counts the resolvers of a library on its classpath"() {
        given: "a field that only the test library resolves"
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { books: [Book!]! libraryBook: Book }
            type Book { title: String! }
            ''')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                List<Book> books() { [] }
            }
            ''')

        then: "the library's class describes its resolvers"
        definition != null
    }

    void "a @Valid of an InputValue fails the compilation of a Groovy resolver, unless its type argument has one: #type"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { books(filter: BookFilter): [Book!]! }
            type Book { title: String! }
            input BookFilter { title: String }
            ''')

        when:
        String message = null
        try {
            buildBeanDefinition('test.GroovyApi', """
                package test

                import io.micronaut.core.annotation.Introspected
                import io.micronaut.graphql.annotation.*
                import io.micronaut.graphql.InputValue
                import jakarta.validation.Valid

                @Introspected
                class Book {
                    String title
                }

                @Introspected
                class BookFilter {
                    String title
                }

                @GraphQLApi
                class GroovyApi {
                    @Query
                    List<Book> books($type filter) { [] }
                }
                """)
        } catch (Throwable e) {
            message = e.message
        }

        then:
        valid ? message == null : message.contains("The argument Query.books(filter) is an InputValue with @Valid, which does not validate"
                + " the input object in it")

        where:
        type                             | valid
        "@Valid InputValue<BookFilter>"  | false
        "InputValue<@Valid BookFilter>"  | true
    }

    void "a Groovy resolver that does not match the schema fails the compilation"() {
        when:
        buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                Book books() { null }
            }
            ''')

        then:
        def e = thrown(Throwable)
        e.message.contains("The field Query.books is a list in the schema, but test.Book is not a collection")
    }

    void "a precompiled generic record, such as a connection, is checked through its accessors"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { bookPage(first: Int): BookConnection! }
            type BookConnection { edges: [BookEdge!]! pageInfo: PageInfo! }
            type BookEdge { node: Book! cursor: String! }
            type PageInfo { hasNextPage: Boolean! hasPreviousPage: Boolean! startCursor: String endCursor: String }
            type Book { title: String! }
            ''')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.pagination.Connection

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                Connection<Book> bookPage(Integer first) { null }
            }
            ''')

        then:
        definition != null
    }

    void "a field that a precompiled generic record does not have still fails the compilation"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { bookPage(first: Int): BookConnection! }
            type BookConnection { edges: [BookEdge!]! pageInfo: PageInfo! totalCount: Int! }
            type BookEdge { node: Book! cursor: String! }
            type PageInfo { hasNextPage: Boolean! hasPreviousPage: Boolean! startCursor: String endCursor: String }
            type Book { title: String! }
            ''')

        when:
        buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.pagination.Connection

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                Connection<Book> bookPage(Integer first) { null }
            }
            ''')

        then:
        def e = thrown(Throwable)
        e.message.contains("No resolver method or property resolves the field BookConnection.totalCount")
    }

    void "a record component renamed for GraphQL does not resolve a field of its Java name"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { books: [Book!]! }
            type Book { title: String! }
            ''')

        when:
        buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            @Introspected
            record Book(@GraphQLName("name") String title) {
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                List<Book> books() { [] }
            }
            ''')

        then:
        def e = thrown(Throwable)
        e.message.contains("No resolver method or property resolves the field Book.title")
    }

    void "a record component ignored for output does not resolve a field"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { books: [Book!]! }
            type Book { title: String! secret: String }
            ''')

        when:
        buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            @Introspected
            record Book(String title, @GraphQLIgnore String secret) {
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                List<Book> books() { [] }
            }
            ''')

        then:
        def e = thrown(Throwable)
        e.message.contains("No resolver method or property resolves the field Book.secret")
    }

    void "the components of a precompiled generic record whose primary constructor is a creator factory are checked"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { page: BookPage! }
            type BookPage { items: [Book!]! total: Int! }
            type Book { title: String! }
            ''')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.processor.CreatedPage

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                CreatedPage<Book> page() { CreatedPage.empty() }
            }
            ''')

        then:
        definition != null
    }

    void "a component of a precompiled generic record that @GraphQLName names for a field is the one checked against it: #page"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { page: BookPage! }
            type BookPage { items: [Book!]! total: Int! }
            type Book { title: String! }
            ''')

        when:
        buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.processor.NamedPages

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                NamedPages.${page}<Book> page() { null }
            }
            """)

        then:
        Throwable failure = thrown()
        failure.message.contains(message)

        where:
        page         | message
        "NamedFirst" | 'BookPage.total'
        "NamedLast"  | 'BookPage.total'
        "NamedTwice" | 'The components count and sum of io.micronaut.graphql.processor.NamedPages$NamedTwice are both named total with @GraphQLName, so which of them the field BookPage.total reads would depend on their order'
    }

    void "an annotation of a precompiled generic record is not one of its components: #page"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { page: BookPage }
            type BookPage { items: [Book!]! total: Int! }
            type Book { title: String! }
            ''')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.processor.NamedPages

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                NamedPages.${page}<Book> page() { null }
            }
            """)

        then:
        definition != null

        where:
        page << ["NamedPage", "NamedPageAndComponent", "NullablePage"]
    }

    void "a field that a named precompiled generic record does not have fails the compilation, even if it has the name of the record"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { page: BookPage }
            type BookPage { items: [Book!]! BookPage: Int! }
            type Book { title: String! }
            ''')

        when:
        buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.processor.NamedPages

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                NamedPages.NamedPage<Book> page() { null }
            }
            ''')

        then:
        Throwable failure = thrown()
        failure.message.contains('No resolver method or property resolves the field BookPage.BookPage: io.micronaut.graphql.processor.NamedPages$NamedPage has no property BookPage')
    }

    void "a field of a precompiled generic record whose introspection does not read the component named for it is checked against the component of its name: #page"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { page: BookPage! }
            type BookPage { items: [Book!]! total: Int! }
            type Book { title: String! }
            ''')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.processor.NamedPages

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                NamedPages.${page}<Book> page() { null }
            }
            """)

        then: "the count, a String, is not read for the field; the int total is"
        definition != null

        where:
        page << ["NamedExcluded", "AccessorNamed"]
    }

    void "a field of a precompiled generic record that another class may introspect is checked against the component named for it, too"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { page: BookPage! }
            type BookPage { items: [Book!]! total: Int! }
            type Book { title: String! }
            ''')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.processor.NamedPages

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                NamedPages.ExternallyNamed<Book> page() { null }
            }
            """)

        then: "the String total does not fit the field, but the int count that an introspection of another class reads does"
        definition != null
    }

    void "the access annotation of a component of a precompiled generic record is checked as that of a property: #description"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { page: BookPage! }
            type BookPage { items: [Book!]! total: Int! }
            type Book { title: String! }
            ''')

        when:
        Throwable failure = null
        BeanDefinition<?> definition = null
        try {
            definition = buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*
            import io.micronaut.graphql.processor.SecuredPages

            @Introspected
            class Book {
                String title
            }

            @GraphQLApi
            class GroovyApi {
                @Query
                SecuredPages.${page}<Book> page() { null }
                ${resolver}
            }
            """)
        } catch (Throwable e) {
            failure = e
        }

        then:
        message == null ? failure == null && definition != null : failure?.message?.contains(message)

        where:
        description                         | page              | resolver                                                                      | message
        "introspected"                      | "Checked"         | ""                                                                            | null
        "introspected without metadata"     | "WithoutMetadata" | ""                                                                            | 'The component total of io.micronaut.graphql.processor.SecuredPages$WithoutMetadata has an access annotation, which cannot be checked, as the introspection of io.micronaut.graphql.processor.SecuredPages$WithoutMetadata is generated without annotation metadata'
        "introspected without it"           | "Excluding"       | ""                                                                            | 'The component total of io.micronaut.graphql.processor.SecuredPages$Excluding has an access annotation, which cannot be checked, as the introspection of io.micronaut.graphql.processor.SecuredPages$Excluding does not include the property'
        "of the record, introspected without it" | "RecordExcluding" | ""                                                                       | 'The component total of io.micronaut.graphql.processor.SecuredPages$RecordExcluding has an access annotation, which cannot be checked, as the introspection of io.micronaut.graphql.processor.SecuredPages$RecordExcluding does not include the property'
        "not introspected"                  | "Plain"           | ""                                                                            | 'The component total of io.micronaut.graphql.processor.SecuredPages$Plain has an access annotation, which is checked only for a type whose properties are read through bean introspection'
        "resolved by a @Field method"       | "Checked"         | '@Field(type = "BookPage") int total(@Source SecuredPages.Checked<Book> page) { 0 }' | 'The component total of io.micronaut.graphql.processor.SecuredPages$Checked has an access annotation, which has no effect, as a @Field method resolves the field BookPage.total'
        "shadowed, resolved by a @Field method" | "Shadowed"  | '@Field(type = "BookPage") int total(@Source SecuredPages.Shadowed<Book> page) { 0 }' | 'The component total of io.micronaut.graphql.processor.SecuredPages$Shadowed has an access annotation, which has no effect, as a @Field method resolves the field BookPage.total'
        "third named, resolved by a @Field method" | "ThreeNamed" | '@Field(type = "BookPage") int total(@Source SecuredPages.ThreeNamed<Book> page) { 0 }' | 'The component third of io.micronaut.graphql.processor.SecuredPages$ThreeNamed has an access annotation, which has no effect, as a @Field method resolves the field BookPage.total'
    }

    void "a method takes the annotations of its contract: #method"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), '''
            type Query { books(first: Int): [Book!]! }
            type Book { title: String! summary(length: Int): String! }
            ''')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.core.annotation.Introspected
            import io.micronaut.graphql.annotation.*

            @Introspected
            class Book {
                String title
            }

            interface Contract<T> {
                @Query List<T> books(@Argument("first") Integer limit)
                @Field String summary(@Source T book, @Argument("length") Integer max)
            }

            @GraphQLApi
            class GroovyApi implements Contract<Book> {
                @Override List<Book> books(Integer limit) { [] }
                $method
            }
            """)

        then:
        definition.executableMethods.find { it.name == 'summary' }.arguments[1].annotationMetadata.stringValue(io.micronaut.graphql.annotation.Argument).get() == 'length'

        where:
        method << ["@Override String summary(Book book, Integer max) { '' }",
                   "String summary(Book book, Integer max) { '' }",
                   "@Delegate Contract<Book> other"]
    }

    void "a contract that a Groovy class does not follow fails the build: #expected"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), 'type Query { transfer(from: ID!, to: ID!): String }')

        when:
        buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.graphql.annotation.*

            interface Contract {
                @Query String transfer(@Argument("from") String source, @Argument("to") String target)
            }

            @GraphQLApi
            class GroovyApi implements Contract {
                @Override String transfer($parameters) { '' }
            }
            """)

        then:
        def e = thrown(Exception)
        e.message.contains(expected)

        where:
        parameters               | expected
        'String to, String from' | 'The parameter to of test.GroovyApi.transfer gets the argument from'
        'String from'            | "the method 'java.lang.String transfer(java.lang.String, java.lang.String)' must be implemented"
    }

    void "a property that implements a contract method fails the build: #property"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), 'type Query { prop: String }')

        when:
        buildBeanDefinition('test.GroovyApi', """
            package test

            import io.micronaut.graphql.annotation.*

            interface Contract {
                @Query("prop") String getProp()
            }

            @GraphQLApi
            class GroovyApi implements Contract {
                $property
            }
            """)

        then:
        def e = thrown(Exception)
        e.message.contains('Write the getter getProp')

        where:
        property << ['String prop = "p"', 'final String prop = "p"']
    }

    void "a property with a written getter implements a contract method"() {
        given:
        Files.writeString(schemaDir.resolve("schema.graphqls"), 'type Query { prop: String }')

        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.GroovyApi', '''
            package test

            import io.micronaut.graphql.annotation.*

            interface Contract {
                @Query("prop") String getProp()
            }

            @GraphQLApi
            class GroovyApi implements Contract {
                private String prop = "p"

                @Override String getProp() { prop }
            }
            ''')

        then:
        definition.executableMethods.find { it.name == 'getProp' } != null
    }
}
