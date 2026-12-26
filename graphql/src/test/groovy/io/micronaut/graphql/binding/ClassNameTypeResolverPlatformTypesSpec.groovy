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

import graphql.TypeResolutionEnvironment
import graphql.schema.GraphQLSchema
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import spock.lang.Shared
import spock.lang.Specification

class ClassNameTypeResolverPlatformTypesSpec extends Specification {

    @Shared
    GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("""
            type Record { id: ID }
            type Enum { id: ID }
            type Object { id: ID }
            type Serializable { id: ID }
            type Comparable { id: ID }
            type GroovyObject { id: ID }
            type Base { id: ID }
            union Anything = Record | Enum | Object | Serializable | Comparable | GroovyObject | Base
            type Query { anything: Anything }
        """), RuntimeWiring.newRuntimeWiring().type("Anything") { it.typeResolver(new ClassNameTypeResolver([:])) }.build())

    void "a value is not resolved to a schema type named after a platform type: #value.class.simpleName"() {
        expect:
        new ClassNameTypeResolver([:]).getType(environment(value)) == null

        where:
        value << [new Unnamed("1"), Shade.DARK, new SerializableThing(), new Object()]
    }

    void "the classes and interfaces of the application are still searched"() {
        expect:
        new ClassNameTypeResolver([:]).getType(environment(new Derived())).name == "Base"
    }

    private TypeResolutionEnvironment environment(Object value) {
        Mock(TypeResolutionEnvironment) {
            getObject() >> value
            getSchema() >> schema
        }
    }

    static record Unnamed(String id) {
    }

    static enum Shade {
        DARK
    }

    static class SerializableThing implements Serializable, Comparable<SerializableThing> {
        @Override
        int compareTo(SerializableThing o) {
            return 0
        }
    }

    static class Base {
    }

    static class Derived extends Base implements Serializable {
    }
}
