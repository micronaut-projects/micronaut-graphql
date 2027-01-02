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
package io.micronaut.graphql.binding;

import graphql.GraphQL;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.SchemaPrinter;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.core.io.scan.ClassPathResourceLoader;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The application builds its schema from the class that the annotation processor generated for
 * the module, and binds the resolver methods that the class lists, without parsing an SDL file
 * or scanning the beans.
 */
@MicronautTest
class GeneratedModuleTest {

    private static final List<String> EXTENSIONS = List.of(".graphqls", ".gqls", ".graphql");

    @Inject
    ApplicationContext context;

    @Inject
    GraphQL graphQL;

    @Test
    void theModuleHasAGeneratedClassAndNoOtherResources() throws IOException {
        List<GraphQLModules> modules = GraphQLModules.load(getClass().getClassLoader());

        assertFalse(modules.isEmpty());
        assertEquals(List.of("graphql/schema.graphqls"), modules.get(0).files().stream().map(GraphQLModules.SchemaFile::path).toList());
        // the processor writes no index of the module, and no copies of its SDL files
        assertFalse(getClass().getClassLoader().getResources("META-INF/micronaut/graphql/modules").hasMoreElements());
    }

    @Test
    void noSdlFileIsReadWhenTheFilesAreNotChecked() throws IOException {
        RecordingClassLoader loader = new RecordingClassLoader(getClass().getClassLoader());
        GraphQLSchemaConfiguration configuration = new GraphQLSchemaConfiguration();
        configuration.setCheckFiles(false);

        TypeDefinitionRegistry registry = GraphQLApiFactory.typeDefinitions(loader, GraphQLModules.load(loader),
                new ResourceResolver(List.of(ClassPathResourceLoader.defaultLoader(loader))), configuration, false);

        assertTrue(loader.read.stream().noneMatch(GeneratedModuleTest::isSchemaFile), () -> "read " + loader.read);
        assertEquals(print(parsed()), print(registry));
    }

    @Test
    void theCheckOfTheFilesReadsTheSdlFiles() {
        RecordingClassLoader loader = new RecordingClassLoader(getClass().getClassLoader());

        GraphQLApiFactory.typeDefinitions(loader, GraphQLModules.load(loader),
                new ResourceResolver(List.of(ClassPathResourceLoader.defaultLoader(loader))), new GraphQLSchemaConfiguration(), false);

        assertTrue(loader.read.contains("graphql/schema.graphqls"), () -> "read " + loader.read);
    }

    @Test
    void theSchemaOfTheApplicationIsBuiltFromTheGeneratedDefinitions() {
        // a definition that the parser builds knows where it is in its file
        assertNull(graphQL.getGraphQLSchema().getQueryType().getDefinition().getSourceLocation());
        assertNull(graphQL.getGraphQLSchema().getQueryType().getFieldDefinition("books").getDefinition().getSourceLocation());
    }

    @Test
    void theModuleListsTheObjectTypeOfEachBoundClass() {
        List<GraphQLModules> modules = GraphQLModules.load(getClass().getClassLoader());

        assertEquals(Map.of("example.binding.Author", "Author", "example.binding.Book", "Book"), ClassNameTypeResolver.typeNames(modules));
    }

    @Test
    void theResolverMethodsAreBoundWithoutScanningTheBeans() throws IOException {
        List<GraphQLModules> modules = GraphQLModules.load(getClass().getClassLoader());
        GraphQLApiFactory.ResolverBinder binder = new GraphQLApiFactory.ResolverBinder(context, context.getBean(GraphQLSchemaConfiguration.class),
                new InputConverter(ConversionService.SHARED), GraphQLApiFactory.rootTypes(parsed()), null, RuntimeWiring.newRuntimeWiring(),
                List.of(), ClassNameTypeResolver.of(modules));

        List<BeanDefinition<?>> scanned = binder.bind(modules);

        assertEquals(List.of(), scanned);
    }

    private static TypeDefinitionRegistry parsed() throws IOException {
        try (InputStream stream = GeneratedModuleTest.class.getClassLoader().getResourceAsStream("graphql/schema.graphqls")) {
            return new SchemaParser().parse(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static String print(TypeDefinitionRegistry registry) {
        return new SchemaPrinter().print(new SchemaGenerator().makeExecutableSchema(registry, RuntimeWiring.MOCKED_WIRING));
    }

    private static boolean isSchemaFile(String name) {
        return EXTENSIONS.stream().anyMatch(name::endsWith);
    }

    /**
     * Records the resources that are read through it.
     */
    static final class RecordingClassLoader extends ClassLoader {

        final Set<String> read = ConcurrentHashMap.newKeySet();

        RecordingClassLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        public URL getResource(String name) {
            read.add(name);
            return super.getResource(name);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            read.add(name);
            return super.getResources(name);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            read.add(name);
            return super.getResourceAsStream(name);
        }
    }
}
