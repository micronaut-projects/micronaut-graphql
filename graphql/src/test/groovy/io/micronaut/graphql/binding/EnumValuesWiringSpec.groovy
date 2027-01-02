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
import spock.lang.Specification

class EnumValuesWiringSpec extends Specification {

    private final TypeDefinitionRegistry registry = new SchemaParser().parse('type Query { genre: Genre } enum Genre { FICTION HISTORY }')

    void "modules that bind a value to different constants fail at startup"() {
        given:
        List<GraphQLModules> bound = modules(['Genre.FICTION=FICTION', 'Genre.HISTORY=HISTORY'], ['Genre.FICTION=NOVEL'])

        when:
        GraphQLApiFactory.wireRenamedEnumValues(bound, registry, RuntimeWiring.newRuntimeWiring())

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("The value FICTION of the GraphQL enum Genre is bound to the Java constant FICTION in one module and to NOVEL in another")
    }

    void "modules that agree are wired, and only enums with a renamed value"() {
        given:
        List<GraphQLModules> bound = modules(['Genre.FICTION=NOVEL', 'Genre.HISTORY=HISTORY'], ['Genre.FICTION=NOVEL'])
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()

        when:
        GraphQLApiFactory.wireRenamedEnumValues(bound, registry, wiring)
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

    private static List<GraphQLModules> modules(List<String>... enumValues) {
        int i = 0
        return enumValues.collect { GraphQLModulesSpec.module("module" + i++, [:], it) }
    }
}
