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
        GraphQLApiFactory.indexedLocations(loader) == ["classpath:" + GraphQLModule.RESOURCES + "main/files/graphql/schema.graphqls"]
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
            Path copy = resources.resolve("files/" + path)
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
