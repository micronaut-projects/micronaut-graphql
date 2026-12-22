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
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.io.ResourceResolver
import io.micronaut.core.io.scan.ClassPathResourceLoader
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.runtime.context.scope.Refreshable
import jakarta.inject.Singleton
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

class GraphQLApiFactorySpec extends Specification {

    static final String SPEC = "GraphQLApiFactorySpec"
    static final String NO_SCHEMA = "No GraphQL schema was found for the @GraphQLApi beans. Add SDL files under src/main/resources/graphql, or set graphql.schema.locations"

    @TempDir
    Path dir

    void "resolver methods that do not fit the schema fail at startup: #problem"() {
        when:
        startWith(problem)

        then:
        def e = thrown(RuntimeException)
        Throwable cause = rootCause(e)
        cause instanceof ConfigurationException
        cause.message == message

        where:
        problem          | message
        "duplicate"      | "The field Query.name is resolved by both String name() of " + Duplicate.name + " and String other() of " + Duplicate.name
        "no mutation"    | "The schema has no mutation type for String change() of " + NoMutation.name + " to resolve a field of"
        "no source"      | "The @Field method String title() of " + NoSource.name + " has no @Source parameter"
        "no types"       | NO_SCHEMA
        "only scalar"    | "The schema has no query type for String name() of " + NoTypes.name + " to resolve a field of"
        "only extension" | "The schema has no query type for String name() of " + NoTypes.name + " to resolve a field of"
    }

    void "two beans that resolve a field with a method they both inherit are named by their own classes"() {
        when:
        startWith("inherited")

        then: "the beans are found in no particular order"
        def e = thrown(RuntimeException)
        Throwable cause = rootCause(e)
        cause instanceof ConfigurationException
        cause.message in [[FirstHeir, SecondHeir], [SecondHeir, FirstHeir]].collect {
            "The field Query.name is resolved by both String name() of " + it[0].name + " and String name() of " + it[1].name
        }
    }

    void "resolver methods resolve the fields of the root types that the schema names, and of the type of their source"() {
        when:
        ExecutionResult result = ApplicationContext.run(["spec.name": SPEC, "spec.problem": "none"]).withCloseable {
            it.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ given item { title ignored } }").build()).toCompletableFuture().join()
        }

        then:
        result.errors.isEmpty()
        result.getData() == ["given": "name", item: [title: "title of 1", ignored: "property"]]
    }

    void "the root types of a schema are those it names, or else those with the conventional names: #sdl"() {
        expect:
        GraphQLApiFactory.rootTypes(new SchemaParser().parse(sdl)) == expected

        where:
        sdl                                                                                              | expected
        "type Query { a: Int } type Subscription { a: Int }"                                             | [query: "Query", subscription: "Subscription"]
        "schema { query: Root } type Root { a: Int } type Mutation { a: Int }"                           | [query: "Root"]
        "schema { query: Root } extend schema { mutation: Changes } type Root { a: Int } type Changes { a: Int }" | [query: "Root", mutation: "Changes"]
        "extend schema { mutation: Changes } type Query { a: Int } type Changes { a: Int }"              | [query: "Query", mutation: "Changes"]
    }

    void "an alias that does not give a built-in scalar a name of its own fails: #aliases"() {
        given:
        def configuration = new GraphQLSchemaConfiguration.ScalarsConfiguration()
        configuration.aliases = aliases

        when:
        GraphQLApiFactory.effectiveScalars(configuration, [])

        then:
        def e = thrown(ConfigurationException)
        e.message == message

        where:
        aliases         | message
        [None: "Alias"] | "Unknown built-in GraphQL scalar 'None' in graphql.schema.scalars.aliases. Known built-in scalars are: BigDecimal, BigInteger, Date, DateTime, LocalDateTime, Long, Time, Upload"
        [Date: " "]     | "Alias for built-in GraphQL scalar 'Date' in graphql.schema.scalars.aliases must not be blank"
        [Date: "Time"]  | "Multiple built-in GraphQL scalars are mapped to 'Time' in graphql.schema.scalars.aliases"
    }

    void "the default SDL file is loaded when no module has any, and none is configured"() {
        given:
        Files.createDirectories(dir.resolve("graphql"))
        Files.writeString(dir.resolve("graphql/schema.graphqls"), "type Query { fromDefault: String }")

        expect:
        load([]).getTypeOrNull("Query").fieldDefinitions*.name == ["fromDefault"]
    }

    void "the SDL files that are configured are loaded, instead of the default"() {
        given:
        Files.createDirectories(dir.resolve("graphql"))
        Files.writeString(dir.resolve("graphql/schema.graphqls"), "type Query { fromDefault: String }")
        Files.writeString(dir.resolve("query.graphqls"), "type Query { a: Item }")
        Files.writeString(dir.resolve("item.graphqls"), "type Item { b: String }")

        when:
        TypeDefinitionRegistry registry = load(["classpath:query.graphqls", "classpath:item.graphqls"])

        then:
        registry.getTypeOrNull("Query").fieldDefinitions*.name == ["a"]
        registry.getTypeOrNull("Item").fieldDefinitions*.name == ["b"]
    }

    void "SDL files that do not exist fail, and tell how to add them: #locations"() {
        when:
        load(locations)

        then:
        def e = thrown(ConfigurationException)
        e.message == message

        where:
        locations                    | message
        []                           | NO_SCHEMA
        ["classpath:none.graphqls"]  | "The GraphQL schema file classpath:none.graphqls does not exist"
    }

    private static void startWith(String problem) {
        ApplicationContext.run(["spec.name": SPEC, "spec.problem": problem]).withCloseable { it.getBean(GraphQL) }
    }

    private static Throwable rootCause(Throwable e) {
        Throwable cause = e
        while (cause.cause != null) {
            cause = cause.cause
        }
        return cause
    }

    private TypeDefinitionRegistry load(List<String> locations) {
        ClassLoader loader = new URLClassLoader([dir.toUri().toURL()] as URL[], (ClassLoader) null)
        def configuration = new GraphQLSchemaConfiguration()
        configuration.locations = locations
        return GraphQLApiFactory.typeDefinitions(loader, new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), configuration, false)
    }

    @Introspected
    static record Item(String id, String ignored) {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", value = "none")
    static class NamedRootSchema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                schema { query: Root }
                type Root { given: String, item: Item }
                type Item { id: ID!, title: String, ignored: String }
            """))
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", pattern = "duplicate|inherited|no mutation|no source")
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("type Query { name: String, title: String }"))
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", pattern = "no types|only scalar|only extension")
    static class RootlessSchema implements TypeDefinitionRegistryConfigurer {

        @Property(name = "spec.problem")
        String problem

        @Override
        void configure(TypeDefinitionRegistry registry) {
            String sdl = ["only scalar": "scalar Date", "only extension": "extend type Query { name: String }"][problem]
            if (sdl != null) {
                registry.merge(new SchemaParser().parse(sdl))
            }
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", pattern = "no types|only scalar|only extension")
    static class NoTypes {
        @Query
        String name() {
            return "a"
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", value = "none")
    static class Valid {
        @Query("given")
        String name() {
            return "name"
        }

        @Query
        Item item() {
            return new Item("1", "property")
        }

        @Field
        String title(@Source Item item) {
            return "title of " + item.id()
        }

        // not a resolver method, though a field has its name
        String ignored(@Source Item item) {
            return "method"
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", value = "duplicate")
    static class Duplicate {
        @Query
        String name() {
            return "a"
        }

        @Query("name")
        String other() {
            return "b"
        }
    }

    static abstract class Named {
        @Query
        String name() {
            return "a"
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", value = "inherited")
    static class FirstHeir extends Named {
    }

    /**
     * Has a proxy, whose class is generated.
     */
    @GraphQLApi
    @Refreshable
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", value = "inherited")
    static class SecondHeir extends Named {
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", value = "no mutation")
    static class NoMutation {
        @Mutation
        String change() {
            return "a"
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "spec.problem", value = "no source")
    static class NoSource {
        @Field
        String title() {
            return "a"
        }
    }
}
