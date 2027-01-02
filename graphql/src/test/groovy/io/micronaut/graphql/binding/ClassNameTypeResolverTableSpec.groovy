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

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.TypeResolutionEnvironment
import graphql.schema.GraphQLSchema
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import io.micronaut.graphql.annotation.GraphQLName
import spock.lang.Shared
import spock.lang.Specification

/**
 * The object types that the generated classes of the modules record for the classes the
 * processor saw, which resolve the type of a value of an interface or union type before its
 * class's annotations are read.
 */
class ClassNameTypeResolverTableSpec extends Specification {

    @Shared
    GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("""
            type Author { name: String }
            type Reader { name: String }
            type Novel { name: String }
            type Story { name: String }
            union Anything = Author | Reader | Novel | Story
            type Query { anything: Anything }
        """), RuntimeWiring.newRuntimeWiring().type("Anything") { it.typeResolver(new ClassNameTypeResolver([:])) }.build())

    void "a class that the table lists resolves to its recorded type, which its own name does not give"() {
        given: "a class without an annotation, whose simple name is no type of the schema"
        ClassNameTypeResolver resolver = new ClassNameTypeResolver([(PlainWriter.name): "Author"])

        expect:
        resolver.getType(environment(new PlainWriter())).name == "Author"
        resolver.typeName(PlainWriter) == "Author"

        and: "a resolver without the table cannot tell its type"
        new ClassNameTypeResolver([:]).getType(environment(new PlainWriter())) == null
    }

    void "the table is looked up before the annotation of the class is read"() {
        given: "a class whose @GraphQLName names another type than the one recorded"
        ClassNameTypeResolver resolver = new ClassNameTypeResolver([(AnnotatedNovel.name): "Novel"])

        expect:
        resolver.getType(environment(new AnnotatedNovel())).name == "Novel"
        resolver.typeName(AnnotatedNovel) == "Novel"

        and: "the annotation names the type without the table"
        new ClassNameTypeResolver([:]).getType(environment(new AnnotatedNovel())).name == "Story"
    }

    void "the superclasses and interfaces of a class the table does not list are looked up in it"() {
        given:
        ClassNameTypeResolver resolver = new ClassNameTypeResolver([(PlainWriter.name): "Author", (Penned.name): "Reader"])

        expect: "a subclass defined only in the test resolves through its tabled superclass"
        resolver.getType(environment(new SpecialWriter())).name == "Author"

        and: "a class resolves through its tabled interface"
        resolver.getType(environment(new Ghost())).name == "Reader"
    }

    void "a class that the table does not list, and a map, resolve as before"() {
        given:
        ClassNameTypeResolver resolver = new ClassNameTypeResolver([(PlainWriter.name): "Author"])

        expect: "by the simple name of the class"
        resolver.getType(environment(new Novel())).name == "Novel"

        and: "by the annotation of the class"
        resolver.getType(environment(new AnnotatedNovel())).name == "Story"

        and: "by the __typename of a map"
        resolver.getType(environment([__typename: "Reader", name: "Ann"])).name == "Reader"
    }

    void "a type that the table records but the schema does not have is skipped"() {
        given:
        ClassNameTypeResolver resolver = new ClassNameTypeResolver([(SpecialWriter.name): "Editor", (PlainWriter.name): "Author"])

        expect:
        resolver.getType(environment(new SpecialWriter())).name == "Author"
    }

    void "an interface that shares the name of a union is searched past"() {
        expect:
        new ClassNameTypeResolver([:]).getType(environment(new Member())).name == "Reader"
    }

    void "each resolver remembers the types of its own schema"() {
        given:
        ClassNameTypeResolver authors = new ClassNameTypeResolver([(PlainWriter.name): "Author"])
        ClassNameTypeResolver readers = new ClassNameTypeResolver([(PlainWriter.name): "Reader"])

        expect:
        authors.getType(environment(new PlainWriter())).name == "Author"
        readers.getType(environment(new PlainWriter())).name == "Reader"
        authors.getType(environment(new PlainWriter())).name == "Author"
    }

    void "the tables of the modules are merged, and a module compiled without one contributes nothing"() {
        when:
        Map<String, String> names = ClassNameTypeResolver.typeNames([
                module("app", ["${PlainWriter.name}=Author", "${Novel.name}=Novel"]),
                module("library", ["${Novel.name}=Novel", "${Ghost.name}=Reader"]),
                GraphQLModules.of(new GraphQLModulesSpec.SdlModule("old", [:], []))])

        then:
        names == [(PlainWriter.name): "Author", (Novel.name): "Novel", (Ghost.name): "Reader"]
    }

    void "a class that two modules map to different types is resolved from its own name, whatever the order of the modules"() {
        given:
        Map<String, GraphQLModules> byId = [
                app    : module("app", ["${Author.name}=Reader", "${PlainWriter.name}=Author"]),
                library: module("library", ["${Author.name}=Story"])]
        List<GraphQLModules> modules = order.collect { byId[it] }

        when:
        ClassNameTypeResolver resolver = ClassNameTypeResolver.of(modules)

        then: "the class is left out of the merged table"
        ClassNameTypeResolver.typeNames(modules) == [(PlainWriter.name): "Author"]
        resolver.getType(environment(new Author())).name == "Author"
        resolver.typeName(Author) == "Author"

        and: "the other entries are kept"
        resolver.getType(environment(new PlainWriter())).name == "Author"

        where:
        order << [["app", "library"], ["library", "app"]]
    }

    void "a query resolves the members of a union through the table of the modules"() {
        given:
        ClassNameTypeResolver resolver = ClassNameTypeResolver.of([module("app", ["${PlainWriter.name}=Author", "${Penned.name}=Reader"])])
        GraphQLSchema executable = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("""
                type Author { name: String }
                type Reader { name: String }
                union Person = Author | Reader
                type Query { people: [Person] }
            """), RuntimeWiring.newRuntimeWiring()
                .type("Person") { it.typeResolver(resolver) }
                .type("Query") { it.dataFetcher("people") { [new PlainWriter(), new Ghost()] } }
                .build())

        when:
        ExecutionResult result = GraphQL.newGraphQL(executable).build().execute("{ people { __typename } }")

        then:
        result.errors.isEmpty()
        result.data == [people: [[__typename: "Author"], [__typename: "Reader"]]]
    }

    private TypeResolutionEnvironment environment(Object value) {
        Mock(TypeResolutionEnvironment) {
            getObject() >> value
            getSchema() >> schema
        }
    }

    private static GraphQLModules module(String id, List<String> entries) {
        String[] lines = entries.collect { it.toString() } as String[]
        return GraphQLModules.of(new GraphQLModulesSpec.SdlModule(id, [:], []) {
            @Override
            String[] typeNames() {
                return lines
            }
        })
    }

    static class PlainWriter {
        String name = "Ann"
    }

    static class SpecialWriter extends PlainWriter {
    }

    static interface Penned {
    }

    static class Ghost implements Penned {
        String name = "Ghost"
    }

    static class Novel {
    }

    static class Author {
    }

    @GraphQLName("Story")
    static class AnnotatedNovel {
    }

    static interface Anything {
    }

    @GraphQLName("Reader")
    static interface Reading {
    }

    static class Member implements Anything, Reading {
    }
}
