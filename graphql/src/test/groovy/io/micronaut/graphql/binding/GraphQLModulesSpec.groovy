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
package io.micronaut.graphql.binding

import graphql.language.SDLDefinition
import graphql.parser.Parser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.core.io.ResourceResolver
import io.micronaut.core.io.scan.ClassPathResourceLoader
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class GraphQLModulesSpec extends Specification {

    @TempDir
    Path dir

    void "the modules are the generated classes on the classpath, by id, a module that is on the classpath twice once"() {
        given: "the service entries of two modules, one of them in two jars"
        Path app = dir.resolve("app")
        Path copy = dir.resolve("copy")
        entry(app, LibraryModule)
        entry(app, AppModule)
        entry(copy, LibraryModule)
        ClassLoader loader = new URLClassLoader([app, copy].collect { it.toUri().toURL() } as URL[], getClass().classLoader)

        when:
        List<GraphQLModules> modules = GraphQLModules.load(loader).findAll { it.id() in ["app", "library"] }

        then:
        modules*.id() == ["app", "library"]
        modules*.generated()*.getClass() == [AppModule, LibraryModule]
        modules[1].files() == [new GraphQLModules.SchemaFile("graphql/schema.graphqls", sha256("type Query { books: [String] }"))]
        modules[1].enumValues() == ["Genre.FICTION=NOVEL"]

        when: "the schema of the classpath"
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader, modules,
                new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then: "the schema has the fields of both modules, though both name their file graphql/schema.graphqls"
        registry.getTypeOrNull("Query") != null
        registry.objectTypeExtensions()["Query"]*.fieldDefinitions.flatten()*.name == ["authors"]
    }

    void "an application whose SDL file #description since it compiled fails to start, and names the file"() {
        given: "the classes, and the resources that the build copied after an SDL file changed"
        Path resources = dir.resolve("resources")
        List<GraphQLModules> modules = [module("app", ["graphql/schema.graphqls": "type Query { books: [String] }", "graphql/authors.graphqls": "extend type Query { authors: [String] }"])]
        Files.createDirectories(resources.resolve("graphql"))
        current.each { path, content -> Files.writeString(resources.resolve(path), content) }
        ClassLoader loader = new URLClassLoader([resources.toUri().toURL()] as URL[], (ClassLoader) null)

        when:
        GraphQLApiFactory.typeDefinitions(loader, modules, new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then:
        def e = thrown(ConfigurationException)
        e.message.contains(problem)
        e.message.contains("Recompile the module")
        e.message.contains("graphql.schema.check-files")

        where:
        description  | current                                                                                                                       | problem
        "changed"    | ["graphql/schema.graphqls": "type Query { books: [Int] }", "graphql/authors.graphqls": "extend type Query { authors: [String] }"] | "graphql/schema.graphqls, at file:"
        "was added"  | ["graphql/schema.graphqls": "type Query { books: [String] }", "graphql/authors.graphqls": "extend type Query { authors: [String] }", "graphql/extra.graphqls": "type Extra { a: Int }"] | "graphql/extra.graphqls, at file:"
        "was deleted" | ["graphql/schema.graphqls": "type Query { books: [String] }"]                                                                 | "graphql/authors.graphqls was deleted since the module app was compiled"
    }

    void "an SDL file added in a directory beside that of the module's only file fails the start, as the module records the schema directory"() {
        given: "a module whose only file is graphql/books/schema.graphqls, and a file graphql/authors/schema.graphqls added since"
        Path resources = dir.resolve("resources")
        List<GraphQLModules> modules = [module("app", ["graphql/books/schema.graphqls": "type Query { books: [String] }"], [], "graphql")]
        Files.createDirectories(resources.resolve("graphql/books"))
        Files.createDirectories(resources.resolve("graphql/authors"))
        Files.writeString(resources.resolve("graphql/books/schema.graphqls"), "type Query { books: [String] }")
        Files.writeString(resources.resolve("graphql/authors/schema.graphqls"), "extend type Query { authors: [String] }")
        ClassLoader loader = new URLClassLoader([resources.toUri().toURL()] as URL[], (ClassLoader) null)

        when:
        GraphQLApiFactory.typeDefinitions(loader, modules, new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("graphql/authors/schema.graphqls, at file:")
        e.message.contains("was added since the module compiled")
        e.message.contains("Recompile the module")
    }

    void "an SDL file added beside the module's only file, in a schema directory that is the root of the classpath, fails the start"() {
        given: "a module compiled from src/main/resources, whose only file is schema.graphqls"
        Path resources = Files.createDirectories(dir.resolve("resources"))
        List<GraphQLModules> modules = [module("app", ["schema.graphqls": "type Query { books: [String] }"], [], "")]
        Files.writeString(resources.resolve("schema.graphqls"), "type Query { books: [String] }")
        Files.writeString(resources.resolve("extra.graphqls"), "extend type Query { authors: [String] }")
        ClassLoader loader = new URLClassLoader([resources.toUri().toURL()] as URL[], (ClassLoader) null)

        when:
        GraphQLApiFactory.typeDefinitions(loader, modules, new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then: "the added file is reported"
        def e = thrown(ConfigurationException)
        e.message.contains("extra.graphqls, at file:")
        e.message.contains("was added since the module compiled")
    }

    void "a module's schema directory is scanned only in the classpath entry that holds its files, though another module's contains it: #files"() {
        given: "a library whose schema directory is graphql, and an application whose schema directory is graphql/app, in other classpath entries"
        Path library = dir.resolve("library")
        Path app = dir.resolve("app")
        Map<String, String> libraryFiles = ["graphql/lib/schema.graphqls": "type Book { title: String }"]
        if (files == "and a file of the same name as the application's, with other content") {
            libraryFiles["graphql/app/schema.graphqls"] = "type Shelf { name: String }"
        } else if (files == "only a copy of the application's file") {
            libraryFiles = ["graphql/app/schema.graphqls": "type Query { books: [Book] }"]
        }
        boolean tie = files == "only a copy of the application's file"
        List<GraphQLModules> modules = [module("library", libraryFiles, [], "graphql"),
                                        module("app", ["graphql/app/schema.graphqls": "type Query { books: [Book] }"], [], "graphql/app")]
        libraryFiles.each { path, content ->
            Files.createDirectories(library.resolve(path).parent)
            Files.writeString(library.resolve(path), content)
        }
        Files.createDirectories(app.resolve("graphql/app"))
        Files.writeString(app.resolve("graphql/app/schema.graphqls"), "type Query { books: [Book] }")

        and: "an SDL file of the application outside its schema directory, such as an example"
        Files.createDirectories(app.resolve("graphql/examples"))
        Files.writeString(app.resolve("graphql/examples/demo.graphqls"), "type Demo { name: String }")
        ClassLoader loader = new URLClassLoader([library, app].collect { it.toUri().toURL() } as URL[], (ClassLoader) null)

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader, modules,
                new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then: "the application starts"
        tie || registry.getTypeOrNull("Book") != null
        registry.getTypeOrNull("Query") != null
        registry.getTypeOrNull("Demo") == null

        when: "a file is added to the library's own schema directory"
        Files.writeString(library.resolve("graphql/extra.graphqls"), "type Extra { name: String }")
        ConfigurationException failure = null
        try {
            GraphQLApiFactory.typeDefinitions(loader, modules, new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)
        } catch (ConfigurationException e) {
            failure = e
        }

        then: "that is reported, unless the library's entry cannot be told from the application's, which hold as many of its files"
        tie ? failure == null : failure.message.contains("graphql/extra.graphqls, at file:") && !failure.message.contains("demo.graphqls")

        where:
        files << ["of its own", "and a file of the same name as the application's, with other content", "only a copy of the application's file"]
    }

    void "an application whose SDL files are those it compiled with starts, as does one that does not check them"() {
        given:
        Path resources = dir.resolve("resources")
        List<GraphQLModules> modules = [module("app", ["graphql/schema.graphqls": "type Query { books: [String] }"])]
        Files.createDirectories(resources.resolve("graphql"))
        Files.writeString(resources.resolve("graphql/schema.graphqls"), content)
        ClassLoader loader = new URLClassLoader([resources.toUri().toURL()] as URL[], (ClassLoader) null)
        def configuration = new GraphQLSchemaConfiguration()
        configuration.checkFiles = check

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader, modules,
                new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), configuration, false)

        then: "the application builds the schema that it compiled with"
        registry.getTypeOrNull("Query").fieldDefinitions*.type*.type*.name == ["String"]

        where:
        content                              | check
        "type Query { books: [String] }"     | true
        "type Query { books: [Int] }"        | false
    }

    void "an SDL file that a library shadows, in an application packaged as a single jar, is not stale"() {
        given: "a library and an application each with graphql/schema.graphqls, of which the jar keeps the application's"
        Path jar = dir.resolve("app")
        List<GraphQLModules> modules = [module("library", ["graphql/schema.graphqls": "type Query { books: [String] }"]),
                                        module("app", ["graphql/schema.graphqls": "extend type Query { authors: [String] }"])]
        Files.createDirectories(jar.resolve("graphql"))
        Files.writeString(jar.resolve("graphql/schema.graphqls"), "extend type Query { authors: [String] }")
        ClassLoader loader = new URLClassLoader([jar.toUri().toURL()] as URL[], (ClassLoader) null)

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader, modules,
                new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then:
        registry.objectTypeExtensions()["Query"]*.fieldDefinitions.flatten()*.name == ["authors"]
    }

    /**
     * Writes the service entry of a generated class of a module, as the annotation processor does.
     */
    static void entry(Path root, Class<? extends GeneratedGraphQLModule> type) {
        Path entry = root.resolve("META-INF/micronaut/" + GeneratedGraphQLModule.name + "/" + type.name)
        Files.createDirectories(entry.parent)
        Files.writeString(entry, "")
    }

    /**
     * @return a module whose generated class builds the definitions of SDL files
     */
    static GraphQLModules module(String id, Map<String, String> files, List<String> enumValues = [], String root = null) {
        return GraphQLModules.of(new SdlModule(id, files, enumValues, root))
    }

    static String sha256(String content) {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes("UTF-8")))
    }

    /**
     * A generated class of a module, which parses SDL rather than building the definitions.
     */
    static class SdlModule implements GeneratedGraphQLModule {
        private final String id
        private final Map<String, String> files
        private final List<String> enumValues
        private final String root

        SdlModule(String id, Map<String, String> files, List<String> enumValues, String root = null) {
            this.id = id
            this.files = files
            this.enumValues = enumValues
            this.root = root
        }

        @Override
        String root() {
            return root
        }

        @Override
        String id() {
            return id
        }

        @Override
        String[] files() {
            return files.keySet() as String[]
        }

        @Override
        String[] hashes() {
            return files.values().collect { sha256(it) } as String[]
        }

        @Override
        SDLDefinition<?>[][] definitions() {
            return files.values().collect { Parser.parse(it).definitions as SDLDefinition<?>[] } as SDLDefinition<?>[][]
        }

        @Override
        String[] enumValues() {
            return enumValues as String[]
        }

        @Override
        String[] fieldProperties() {
            return new String[0]
        }

        @Override
        String[] inputProperties() {
            return new String[0]
        }

        @Override
        String[] apis() {
            return new String[0]
        }

        @Override
        GeneratedResolver[] resolvers() {
            return new GeneratedResolver[0]
        }
    }

    static class LibraryModule extends SdlModule {
        LibraryModule() {
            super("library", ["graphql/schema.graphqls": "type Query { books: [String] }"], ["Genre.FICTION=NOVEL"])
        }
    }

    static class AppModule extends SdlModule {
        AppModule() {
            super("app", ["graphql/schema.graphqls": "extend type Query { authors: [String] }"], [])
        }
    }
}
