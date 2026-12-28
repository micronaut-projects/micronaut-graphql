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
import graphql.language.SDLDefinition
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.aop.Around
import io.micronaut.aop.InterceptorBean
import io.micronaut.aop.MethodInterceptor
import io.micronaut.aop.MethodInvocationContext
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.io.ResourceLoader
import io.micronaut.core.io.ResourceResolver
import io.micronaut.core.io.scan.ClassPathResourceLoader
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import jakarta.inject.Singleton
import spock.lang.Specification
import spock.lang.TempDir

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Stream

import static io.micronaut.graphql.binding.SchemaNodes.field
import static io.micronaut.graphql.binding.SchemaNodes.objectType
import static io.micronaut.graphql.binding.SchemaNodes.type

/**
 * The schema and the wiring that the runtime builds from the classes the annotation processor
 * generates for the modules.
 */
class GeneratedModulesSpec extends Specification {

    static final String SPEC = "GeneratedModulesSpec"

    @TempDir
    Path dir

    void "the definitions of the generated classes are merged without reading any SDL file"() {
        given:
        List<GraphQLModules> modules = [
                module("library", ["graphql/schema.graphqls": [objectType(false, null, null, "Query", null, null,
                        [field(null, null, "books", null, type("String"), null)] as graphql.language.FieldDefinition[])]]),
                module("app", ["graphql/app.graphqls": [objectType(true, null, null, "Query", null, null,
                        [field(null, null, "count", null, type("Int"), null)] as graphql.language.FieldDefinition[])]])]

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(getClass().classLoader, modules, unreadable(), unchecked(), false)

        then:
        registry.getTypeOrNull("Query").fieldDefinitions*.name == ["books"]
        registry.objectTypeExtensions()["Query"]*.fieldDefinitions.flatten()*.name == ["count"]
    }

    void "a file that two modules were compiled with is merged once"() {
        given:
        def query = { objectType(false, null, null, "Query", null, null, [field(null, null, "books", null, type("String"), null)] as graphql.language.FieldDefinition[]) }
        List<GraphQLModules> modules = [module("main", ["graphql/schema.graphqls": [query()]]), module("test", ["graphql/schema.graphqls": [query()]])]

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(getClass().classLoader, modules, unreadable(), unchecked(), false)

        then:
        registry.getTypeOrNull("Query").fieldDefinitions*.name == ["books"]
    }

    void "explicit locations are parsed, rather than the generated definitions"() {
        given:
        Path resources = dir.resolve("resources")
        java.nio.file.Files.createDirectories(resources)
        java.nio.file.Files.writeString(resources.resolve("explicit.graphqls"), "type Query { explicit: String }")
        ClassLoader loader = new URLClassLoader([resources.toUri().toURL()] as URL[], getClass().classLoader)
        List<GraphQLModules> modules = [module("library", ["graphql/schema.graphqls": [objectType(false, null, null, "Query", null, null,
                [field(null, null, "books", null, type("String"), null)] as graphql.language.FieldDefinition[])]])]
        GraphQLSchemaConfiguration configuration = unchecked()
        configuration.locations = ["classpath:explicit.graphqls"]

        when:
        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader, modules,
                new ResourceResolver([ClassPathResourceLoader.defaultLoader(loader)]), configuration, false)

        then:
        registry.getTypeOrNull("Query").fieldDefinitions*.name == ["explicit"]
    }

    void "a bean that is listed without a resolver is scanned, in case it has one by now"() {
        given: "a module that was compiled before the bean had its first resolver method"
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()
        GraphQLModules module = module("app", [:], [
                resolver(GeneratedApi, "books", ["java.lang.String"], "query", null, "books"),
                resolver(GeneratedApi, "books", [], "query", null, "allBooks"),
                resolver(GeneratedApi, "length", [String.name], null, "Book", "length"),
                resolver(ProxiedApi, "proxied", [], "query", null, "proxied")],
                [GeneratedApi.name, ProxiedApi.name, UnlistedApi.name])

        when:
        List scanned = binder(context, wiring).bind([module])

        then:
        scanned*.beanType == [UnlistedApi]
        graphQL("type Query { unlisted: String } type Book { length: Int }", wiring).execute("{ unlisted }").data == [unlisted: "unlisted"]

        cleanup:
        context.close()
    }

    void "the resolver methods that the generated classes list are bound without scanning their beans"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()
        GraphQLModules module = module("app", [:], [
                resolver(GeneratedApi, "books", ["java.lang.String"], "query", null, "books"),
                resolver(GeneratedApi, "books", [], "query", null, "allBooks"),
                resolver(GeneratedApi, "length", [String.name], null, "Book", "length"),
                resolver(ProxiedApi, "proxied", [], "query", null, "proxied"),
                // a bean that its requirements disable
                resolver(DisabledApi, "disabled", [], "query", null, "disabled")],
                [GeneratedApi.name, ProxiedApi.name, DisabledApi.name])

        when:
        List scanned = binder(context, wiring).bind([module])

        then: "only the bean that no module lists is scanned"
        scanned*.beanType == [UnlistedApi]

        when:
        GraphQL graphQL = graphQL('''
            type Query { books(prefix: String): [String] allBooks: [String] proxied: String disabled: String unlisted: String }
            type Book { length: Int }
            ''', wiring)
        ExecutionResult result = graphQL.execute('{ books(prefix: "D") allBooks proxied disabled unlisted }')

        then:
        result.errors.isEmpty()
        result.data == [books: ["Dune"], allBooks: ["Dune", "SPQR"], proxied: "proxied", disabled: null, unlisted: "unlisted"]
        context.getBean(CountingInterceptor).calls.get() == 1

        cleanup:
        context.close()
    }

    void "a bean whose class changed since its module compiled is scanned"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()
        GraphQLModules module = module("app", [:], [
                resolver(GeneratedApi, "books", ["java.lang.String"], "query", null, "books"),
                resolver(GeneratedApi, "books", [], "query", null, "allBooks"),
                resolver(GeneratedApi, "length", [String.name], null, "Book", "length"),
                resolver(ProxiedApi, "removed", [], "query", null, "removed"),
                resolver(UnlistedApi, "unlisted", [], "query", null, "unlisted")],
                [GeneratedApi.name, ProxiedApi.name, UnlistedApi.name])

        when:
        List scanned = binder(context, wiring).bind([module])

        then: "only the bean whose listed method is gone is scanned"
        scanned.size() == 1
        ProxiedApi.isAssignableFrom(scanned[0].beanType)
        wiring.build().dataFetchers["Query"].keySet() == ["books", "allBooks", "proxied", "unlisted"] as Set

        cleanup:
        context.close()
    }

    void "a bean whose only method of a name has other parameters than its module compiled with is scanned"() {
        given: "a module compiled when the method proxied took a String"
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()
        GraphQLModules module = module("app", [:], [
                resolver(GeneratedApi, "books", ["java.lang.String"], "query", null, "books"),
                resolver(GeneratedApi, "books", [], "query", null, "allBooks"),
                resolver(GeneratedApi, "length", [String.name], null, "Book", "length"),
                resolver(ProxiedApi, "proxied", ["java.lang.String"], "query", null, "proxied"),
                resolver(UnlistedApi, "unlisted", [], "query", null, "unlisted")],
                [GeneratedApi.name, ProxiedApi.name, UnlistedApi.name])

        when:
        List scanned = binder(context, wiring).bind([module])

        then: "the method is bound as it is now, by the scan of its bean"
        scanned.size() == 1
        ProxiedApi.isAssignableFrom(scanned[0].beanType)
        wiring.build().dataFetchers["Query"].keySet() == ["books", "allBooks", "proxied", "unlisted"] as Set

        cleanup:
        context.close()
    }

    void "a field that the resolver methods of two modules resolve fails"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])
        List<GraphQLModules> modules = [
                module("one", [:], [resolver(GeneratedApi, "books", ["java.lang.String"], "query", null, "books")], [GeneratedApi.name]),
                module("two", [:], [resolver(ProxiedApi, "proxied", [], "query", null, "books")], [ProxiedApi.name, UnlistedApi.name])]

        when:
        binder(context, RuntimeWiring.newRuntimeWiring()).bind(modules)

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("The field Query.books is resolved by both")

        cleanup:
        context.close()
    }

    private static ResolverBinderFactory binder(ApplicationContext context, RuntimeWiring.Builder wiring) {
        return new ResolverBinderFactory(context, wiring)
    }

    private static GraphQL graphQL(String sdl, RuntimeWiring.Builder wiring) {
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(sdl), wiring.build())).build()
    }

    private static GeneratedResolver resolver(Class<?> bean, String method, List<String> parameterTypes, String operation, String typeName, String field) {
        return new GeneratedResolver(bean.name, method, parameterTypes as String[], operation, typeName, field, false, false)
    }

    private static GraphQLSchemaConfiguration unchecked() {
        GraphQLSchemaConfiguration configuration = new GraphQLSchemaConfiguration()
        configuration.checkFiles = false
        return configuration
    }

    /**
     * A resolver of resources that fails the test when anything is read.
     */
    private static ResourceResolver unreadable() {
        return new ResourceResolver([new ResourceLoader() {
            @Override
            Optional<InputStream> getResourceAsStream(String path) {
                throw new AssertionError("read " + path)
            }

            @Override
            Optional<URL> getResource(String path) {
                throw new AssertionError("read " + path)
            }

            @Override
            Stream<URL> getResources(String name) {
                throw new AssertionError("read " + name)
            }

            @Override
            boolean supportsPrefix(String path) {
                return true
            }

            @Override
            ResourceLoader forBase(String basePath) {
                return this
            }
        }])
    }

    private static GraphQLModules module(String id, Map<String, List<SDLDefinition<?>>> files, List<GeneratedResolver> resolvers = [],
                                         List<String> apis = []) {
        GeneratedGraphQLModule generated = new GeneratedGraphQLModule() {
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
                return files.keySet().collect { "sha-of-" + it } as String[]
            }

            @Override
            SDLDefinition<?>[][] definitions() {
                return files.values().collect { it as SDLDefinition<?>[] } as SDLDefinition<?>[][]
            }

            @Override
            String[] enumValues() {
                return new String[0]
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
                return apis as String[]
            }

            @Override
            GeneratedResolver[] resolvers() {
                return resolvers as GeneratedResolver[]
            }
        }
        List<GraphQLModules.SchemaFile> schemaFiles = files.keySet().collect { new GraphQLModules.SchemaFile(it, "sha-of-" + it) }
        return new GraphQLModules(id, schemaFiles, [], [], [], generated, null)
    }

    /**
     * Builds the binder of the runtime for a context.
     */
    static class ResolverBinderFactory {
        private final GraphQLApiFactory.ResolverBinder binder

        ResolverBinderFactory(ApplicationContext context, RuntimeWiring.Builder wiring) {
            binder = new GraphQLApiFactory.ResolverBinder(context, context.getBean(GraphQLSchemaConfiguration),
                    new InputConverter(ConversionService.SHARED), [query: "Query"], null, wiring, List.of(), new ClassNameTypeResolver([:]))
        }

        List bind(List<GraphQLModules> modules) {
            return binder.bind(modules)
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @GraphQLApi
    static class GeneratedApi {

        @Query
        List<String> books(String prefix) {
            return ["Dune", "SPQR"].findAll { it.startsWith(prefix) }
        }

        @Query
        List<String> books() {
            return ["Dune", "SPQR"]
        }

        @Field
        int length(@Source String book) {
            return book.length()
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Around
    @interface Counted {
    }

    @Requires(property = "spec.name", value = SPEC)
    @InterceptorBean(Counted)
    static class CountingInterceptor implements MethodInterceptor<Object, Object> {
        final AtomicInteger calls = new AtomicInteger()

        @Override
        Object intercept(MethodInvocationContext<Object, Object> context) {
            calls.incrementAndGet()
            return context.proceed()
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @GraphQLApi
    @Counted
    static class ProxiedApi {

        @Query
        String proxied() {
            return "proxied"
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = "generated.disabled.enabled")
    @GraphQLApi
    static class DisabledApi {

        @Query
        String disabled() {
            return "disabled"
        }
    }

    @Requires(property = "spec.name", value = SPEC)
    @GraphQLApi
    @Singleton
    static class UnlistedApi {

        @Query
        String unlisted() {
            return "unlisted"
        }
    }
}
