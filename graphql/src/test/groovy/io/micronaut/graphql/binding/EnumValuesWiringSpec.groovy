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

import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.graphql.annotation.GraphQLModule
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

class EnumValuesWiringSpec extends Specification {

    @TempDir
    Path dir

    private final TypeDefinitionRegistry registry = new SchemaParser().parse('type Query { genre: Genre } enum Genre { FICTION HISTORY }')

    void "modules that bind a value to different constants fail at startup"() {
        given:
        ClassLoader loader = modules(['Genre.FICTION=FICTION', 'Genre.HISTORY=HISTORY'], ['Genre.FICTION=NOVEL'])

        when:
        GraphQLApiFactory.wireRenamedEnumValues(loader, registry, RuntimeWiring.newRuntimeWiring())

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("The value FICTION of the GraphQL enum Genre is bound to the Java constant FICTION in one module and to NOVEL in another")
    }

    void "modules that agree are wired, and only enums with a renamed value"() {
        given:
        ClassLoader loader = modules(['Genre.FICTION=NOVEL', 'Genre.HISTORY=HISTORY'], ['Genre.FICTION=NOVEL'])
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()

        when:
        GraphQLApiFactory.wireRenamedEnumValues(loader, registry, wiring)
        def provider = wiring.build().enumValuesProviders['Genre']

        then:
        provider.getValue('FICTION') == 'NOVEL'
        provider.getValue('HISTORY') == 'HISTORY'

        when:
        RuntimeWiring.Builder identity = RuntimeWiring.newRuntimeWiring()
        GraphQLApiFactory.wireRenamedEnumValues(modules(['Genre.FICTION=FICTION']), registry, identity)

        then:
        identity.build().enumValuesProviders['Genre'] == null
    }

    private ClassLoader modules(List<String>... indexes) {
        List<URL> urls = []
        indexes.eachWithIndex { List<String> lines, int i ->
            Path module = dir.resolve("module" + i)
            String className = GraphQLModule.PACKAGE + "." + GraphQLModule.CLASS_PREFIX + "module" + i
            Path entry = module.resolve("META-INF/micronaut/" + GraphQLModule.name + "/" + className)
            Files.createDirectories(entry.parent)
            Files.writeString(entry, "")
            Path index = module.resolve(GraphQLModule.RESOURCES + "module" + i + "/index")
            Files.createDirectories(index.parent)
            Files.writeString(index, lines.collect { "enum " + it }.join("\n") + "\n")
            urls << module.toUri().toURL()
        }
        return new URLClassLoader(urls as URL[], (ClassLoader) null)
    }
}
