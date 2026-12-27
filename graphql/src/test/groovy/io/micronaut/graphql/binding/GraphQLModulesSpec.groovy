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

import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.core.io.ResourceResolver
import io.micronaut.core.io.scan.ClassPathResourceLoader
import io.micronaut.graphql.annotation.GraphQLModule
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

class GraphQLModulesSpec extends Specification {

    @TempDir
    Path dir

    void "the SDL files of every module are loaded, though two modules name theirs the same"() {
        given: "a library and an application, packaged in one directory as in a single jar, each with graphql/schema.graphqls"
        Path jar = dir.resolve("app")
        module(jar, "library", ["graphql/schema.graphqls": "type Query { books: [String] }"])
        module(jar, "app", ["graphql/schema.graphqls": "extend type Query { authors: [String] }"])
        ClassLoader loader = new URLClassLoader([jar.toUri().toURL()] as URL[], (ClassLoader) null)

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader,
                new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then: "the schema has the fields of both modules"
        registry.getTypeOrNull("Query") != null
        registry.objectTypeExtensions()["Query"]*.fieldDefinitions.flatten()*.name == ["authors"]
    }

    void "a file that two modules were compiled with is loaded once"() {
        given:
        Path jar = dir.resolve("app")
        module(jar, "main", ["graphql/schema.graphqls": "type Query { books: [String] }"])
        module(jar, "test", ["graphql/schema.graphqls": "type Query { books: [String] }"])
        ClassLoader loader = new URLClassLoader([jar.toUri().toURL()] as URL[], (ClassLoader) null)

        expect:
        GraphQLApiFactory.indexedLocations(loader) == ["classpath:" + GraphQLModule.RESOURCES + "main/files/" + sha256("type Query { books: [String] }") + ".graphqls"]
    }

    void "an application whose SDL file #description since it compiled fails to start, and names the file"() {
        given: "the classes, and the resources that the build copied after an SDL file changed"
        Path classes = dir.resolve("classes")
        Path resources = dir.resolve("resources")
        module(classes, "app", ["graphql/schema.graphqls": "type Query { books: [String] }", "graphql/authors.graphqls": "extend type Query { authors: [String] }"])
        Files.createDirectories(resources.resolve("graphql"))
        current.each { path, content -> Files.writeString(resources.resolve(path), content) }
        ClassLoader loader = new URLClassLoader([classes, resources].collect { it.toUri().toURL() } as URL[], (ClassLoader) null)

        when:
        GraphQLApiFactory.typeDefinitions(loader, new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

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

    void "an SDL file added in a directory beside that of the module's only file fails the start, as the index records the schema directory"() {
        given: "a module whose only file is graphql/books/schema.graphqls, and a file graphql/authors/schema.graphqls added since"
        Path classes = dir.resolve("classes")
        Path resources = dir.resolve("resources")
        module(classes, "app", ["graphql/books/schema.graphqls": "type Query { books: [String] }"], ["root graphql"])
        Files.createDirectories(resources.resolve("graphql/books"))
        Files.createDirectories(resources.resolve("graphql/authors"))
        Files.writeString(resources.resolve("graphql/books/schema.graphqls"), "type Query { books: [String] }")
        Files.writeString(resources.resolve("graphql/authors/schema.graphqls"), "extend type Query { authors: [String] }")
        ClassLoader loader = new URLClassLoader([classes, resources].collect { it.toUri().toURL() } as URL[], (ClassLoader) null)

        when:
        GraphQLApiFactory.typeDefinitions(loader, new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("graphql/authors/schema.graphqls, at file:")
        e.message.contains("was added since the module compiled")
        e.message.contains("Recompile the module")
    }

    void "an SDL file added beside the module's only file, in a schema directory that is the root of the classpath, fails the start"() {
        given: "a module compiled from src/main/resources, whose only file is schema.graphqls, and whose copies are in the same directory"
        Path resources = dir.resolve("resources")
        module(resources, "app", ["schema.graphqls": "type Query { books: [String] }"], ["root /"])
        Files.writeString(resources.resolve("schema.graphqls"), "type Query { books: [String] }")
        Files.writeString(resources.resolve("extra.graphqls"), "extend type Query { authors: [String] }")
        ClassLoader loader = new URLClassLoader([resources.toUri().toURL()] as URL[], (ClassLoader) null)

        when:
        GraphQLApiFactory.typeDefinitions(loader, new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then: "the added file is reported, and the copies of the module are not"
        def e = thrown(ConfigurationException)
        e.message.contains("extra.graphqls, at file:")
        e.message.contains("was added since the module compiled")
        !e.message.contains(GraphQLModule.RESOURCES)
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
        module(library, "library", libraryFiles, ["root graphql"])
        libraryFiles.each { path, content ->
            Files.createDirectories(library.resolve(path).parent)
            Files.writeString(library.resolve(path), content)
        }
        module(app, "app", ["graphql/app/schema.graphqls": "type Query { books: [Book] }"], ["root graphql/app"])
        Files.createDirectories(app.resolve("graphql/app"))
        Files.writeString(app.resolve("graphql/app/schema.graphqls"), "type Query { books: [Book] }")

        and: "an SDL file of the application outside its schema directory, such as an example"
        Files.createDirectories(app.resolve("graphql/examples"))
        Files.writeString(app.resolve("graphql/examples/demo.graphqls"), "type Demo { name: String }")
        ClassLoader loader = new URLClassLoader([library, app].collect { it.toUri().toURL() } as URL[], (ClassLoader) null)

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader,
                new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then: "the application starts"
        tie || registry.getTypeOrNull("Book") != null
        registry.getTypeOrNull("Query") != null
        registry.getTypeOrNull("Demo") == null

        when: "a file is added to the library's own schema directory"
        Files.writeString(library.resolve("graphql/extra.graphqls"), "type Extra { name: String }")
        ConfigurationException failure = null
        try {
            GraphQLApiFactory.typeDefinitions(loader, new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)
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
        Path classes = dir.resolve("classes")
        Path resources = dir.resolve("resources")
        module(classes, "app", ["graphql/schema.graphqls": "type Query { books: [String] }"])
        Files.createDirectories(resources.resolve("graphql"))
        Files.writeString(resources.resolve("graphql/schema.graphqls"), content)
        ClassLoader loader = new URLClassLoader([classes, resources].collect { it.toUri().toURL() } as URL[], (ClassLoader) null)
        def configuration = new GraphQLSchemaConfiguration()
        configuration.checkFiles = check

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader,
                new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), configuration, false)

        then: "the application loads the copy that it compiled with"
        registry.getTypeOrNull("Query").fieldDefinitions*.type*.type*.name == ["String"]

        where:
        content                              | check
        "type Query { books: [String] }"     | true
        "type Query { books: [Int] }"        | false
    }

    void "an SDL file that a library shadows, in an application packaged as a single jar, is not stale"() {
        given: "a library and an application each with graphql/schema.graphqls, of which the jar keeps the application's"
        Path jar = dir.resolve("app")
        module(jar, "library", ["graphql/schema.graphqls": "type Query { books: [String] }"])
        module(jar, "app", ["graphql/schema.graphqls": "extend type Query { authors: [String] }"])
        Files.createDirectories(jar.resolve("graphql"))
        Files.writeString(jar.resolve("graphql/schema.graphqls"), "extend type Query { authors: [String] }")
        ClassLoader loader = new URLClassLoader([jar.toUri().toURL()] as URL[], (ClassLoader) null)

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader,
                new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), new GraphQLSchemaConfiguration(), false)

        then:
        registry.objectTypeExtensions()["Query"]*.fieldDefinitions.flatten()*.name == ["authors"]
    }

    /**
     * Writes the resources of a module as the annotation processor does.
     */
    static void module(Path root, String id, Map<String, String> files, List<String> extraLines = []) {
        String className = GraphQLModule.PACKAGE + "." + GraphQLModule.CLASS_PREFIX + id
        Path entry = root.resolve("META-INF/micronaut/" + GraphQLModule.name + "/" + className)
        Files.createDirectories(entry.parent)
        Files.writeString(entry, "")
        Path resources = root.resolve(GraphQLModule.RESOURCES + id)
        List<String> index = []
        files.each { path, content ->
            Path copy = resources.resolve("files/" + sha256(content) + ".graphqls")
            Files.createDirectories(copy.parent)
            Files.writeString(copy, content)
            index << "file " + path + " " + sha256(content)
        }
        index.addAll(extraLines)
        Files.createDirectories(resources)
        Files.writeString(resources.resolve("index"), index.join("\n") + "\n")
    }

    static String sha256(String content) {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes("UTF-8")))
    }
}
