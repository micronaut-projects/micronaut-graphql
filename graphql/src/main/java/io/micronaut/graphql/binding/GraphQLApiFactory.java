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
import graphql.language.InterfaceTypeDefinition;
import graphql.language.OperationTypeDefinition;
import graphql.language.TypeDefinition;
import graphql.language.UnionTypeDefinition;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.TypeRuntimeWiring;
import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.SupplierUtil;
import io.micronaut.graphql.DataLoaderRegistrar;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.scheduling.annotation.ExecuteOn;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;

/**
 * Builds the {@link GraphQL} bean from the SDL files of the application and the resolver methods
 * of its {@link GraphQLApi} beans, unless the application defines a {@link GraphQL} bean of its
 * own.
 *
 * @since 6.0.0
 */
@Factory
@Requires(condition = GraphQLApiCondition.class)
final class GraphQLApiFactory {

    /**
     * The resource that lists the SDL files the annotation processor found, one classpath path
     * per line. Each module that has SDL files writes one.
     */
    static final String SCHEMA_INDEX = "META-INF/micronaut/graphql/schema-files";

    private static final String DEFAULT_SCHEMA = "graphql/schema.graphqls";
    private static final String CLASSPATH = "classpath:";

    /**
     * @param beanContext       the bean context
     * @param resourceResolver  resolves the SDL files
     * @param configuration     the schema configuration
     * @param configurers       the runtime wiring configurers
     * @param conversionService converts arguments
     * @return the GraphQL instance
     */
    @Singleton
    @Requires(missingBeans = GraphQL.class)
    GraphQL graphQL(BeanContext beanContext,
                    ResourceResolver resourceResolver,
                    GraphQLSchemaConfiguration configuration,
                    List<RuntimeWiringConfigurer> configurers,
                    ConversionService conversionService) {
        TypeDefinitionRegistry registry = typeDefinitions(beanContext.getClassLoader(), resourceResolver, configuration);
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring();
        bindResolvers(beanContext, configuration, new InputConverter(conversionService), rootTypes(registry), wiring);
        for (TypeDefinition<?> type : registry.types().values()) {
            if (type instanceof InterfaceTypeDefinition || type instanceof UnionTypeDefinition) {
                wiring.type(TypeRuntimeWiring.newTypeWiring(type.getName()).typeResolver(ClassNameTypeResolver.INSTANCE));
            }
        }
        List<RuntimeWiringConfigurer> sorted = new ArrayList<>(configurers);
        OrderUtil.sort(sorted);
        for (RuntimeWiringConfigurer configurer : sorted) {
            configurer.configure(wiring);
        }
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(registry, wiring.build());
        return GraphQL.newGraphQL(schema).build();
    }

    /**
     * Gives each request a data loader registry of its own, in which the data loaders of
     * {@link Batched} fields are created the first time each field is fetched.
     *
     * @return the registrar
     */
    @Singleton
    @Requires(condition = BatchedFieldsCondition.class)
    DataLoaderRegistrar batchedFieldsRegistrar() {
        return (registry, request) -> {
            // The loaders are created on first use, see BatchedDataFetcher
        };
    }

    private void bindResolvers(BeanContext beanContext,
                               GraphQLSchemaConfiguration configuration,
                               InputConverter converter,
                               Map<String, String> rootTypes,
                               RuntimeWiring.Builder wiring) {
        Map<String, ExecutableMethod<?, ?>> bound = new HashMap<>();
        for (BeanDefinition<?> definition : beanContext.getBeanDefinitions(Qualifiers.byStereotype(GraphQLApi.class))) {
            Supplier<Object> bean = SupplierUtil.memoized(() -> beanContext.getBean(definition));
            for (ExecutableMethod<?, ?> executableMethod : definition.getExecutableMethods()) {
                String typeName = typeName(executableMethod, rootTypes);
                if (typeName == null) {
                    continue;
                }
                String fieldName = fieldName(executableMethod);
                String coordinate = typeName + "." + fieldName;
                ExecutableMethod<?, ?> previous = bound.put(coordinate, executableMethod);
                if (previous != null) {
                    throw new ConfigurationException("The field " + coordinate + " is resolved by both "
                            + previous.getDescription(true) + " and " + executableMethod.getDescription(true));
                }
                boolean subscription = executableMethod.hasStereotype(Subscription.class);
                @SuppressWarnings("unchecked")
                ResolverMethod method = new ResolverMethod((ExecutableMethod<Object, Object>) executableMethod, bean,
                        subscription ? null : executor(beanContext, configuration, executableMethod));
                DataFetcher<?> dataFetcher = executableMethod.hasAnnotation(Batched.class)
                        ? new BatchedDataFetcher(coordinate, method)
                        : new ResolverDataFetcher(method, converter, subscription);
                wiring.type(typeName, builder -> builder.dataFetcher(fieldName, dataFetcher));
            }
        }
    }

    private static @Nullable String typeName(ExecutableMethod<?, ?> method, Map<String, String> rootTypes) {
        if (method.hasStereotype(Query.class)) {
            return rootTypes.get("query");
        }
        if (method.hasStereotype(Mutation.class)) {
            return rootTypes.get("mutation");
        }
        if (method.hasStereotype(Subscription.class)) {
            return rootTypes.get("subscription");
        }
        if (!method.hasStereotype(Field.class)) {
            return null;
        }
        return method.stringValue(Field.class, "type").filter(s -> !s.isEmpty()).orElseGet(() -> sourceTypeName(method));
    }

    private static String sourceTypeName(ExecutableMethod<?, ?> method) {
        for (Argument<?> argument : method.getArguments()) {
            if (argument.getAnnotationMetadata().hasAnnotation(Source.class)) {
                Class<?> type = argument.getType();
                if (Collection.class.isAssignableFrom(type)) {
                    type = argument.getFirstTypeVariable().<Class<?>>map(Argument::getType).orElse(Object.class);
                }
                return ClassNameTypeResolver.typeName(type);
            }
        }
        throw new ConfigurationException("The @Field method " + method.getDescription(true) + " has no @Source parameter");
    }

    private static String fieldName(ExecutableMethod<?, ?> method) {
        for (Class<? extends java.lang.annotation.Annotation> annotation : List.of(Query.class, Mutation.class, Subscription.class, Field.class)) {
            if (method.hasStereotype(annotation)) {
                return method.stringValue(annotation).filter(s -> !s.isEmpty()).orElse(method.getMethodName());
            }
        }
        return method.getMethodName();
    }

    private static @Nullable Executor executor(BeanContext beanContext, GraphQLSchemaConfiguration configuration, ExecutableMethod<?, ?> method) {
        String name = method.stringValue(ExecuteOn.class).orElse(null);
        if (name == null) {
            if (!configuration.isOffloadBlocking() || !ResolverMethod.blocks(method)) {
                return null;
            }
            name = configuration.getBlockingExecutor();
        }
        return beanContext.getBean(ExecutorService.class, Qualifiers.byName(name));
    }

    private static Map<String, String> rootTypes(TypeDefinitionRegistry registry) {
        Map<String, String> roots = new HashMap<>(Map.of("query", "Query", "mutation", "Mutation", "subscription", "Subscription"));
        registry.schemaDefinition().ifPresent(schema -> {
            for (OperationTypeDefinition operation : schema.getOperationTypeDefinitions()) {
                roots.put(operation.getName(), operation.getTypeName().getName());
            }
        });
        return roots;
    }

    private static TypeDefinitionRegistry typeDefinitions(ClassLoader classLoader,
                                                          ResourceResolver resourceResolver,
                                                          GraphQLSchemaConfiguration configuration) {
        List<String> locations = configuration.getLocations().isEmpty() ? indexedLocations(classLoader) : configuration.getLocations();
        if (locations.isEmpty() && resourceResolver.getResource(CLASSPATH + DEFAULT_SCHEMA).isPresent()) {
            locations = List.of(CLASSPATH + DEFAULT_SCHEMA);
        }
        if (locations.isEmpty()) {
            throw new ConfigurationException("No GraphQL schema was found for the @GraphQLApi beans. Add SDL files under"
                    + " src/main/resources/graphql, or set " + GraphQLSchemaConfiguration.PREFIX + ".locations");
        }
        TypeDefinitionRegistry registry = new TypeDefinitionRegistry();
        SchemaParser parser = new SchemaParser();
        for (String location : locations) {
            InputStream stream = resourceResolver.getResourceAsStream(location)
                    .orElseThrow(() -> new ConfigurationException("The GraphQL schema file " + location + " does not exist"));
            try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                registry.merge(parser.parse(reader));
            } catch (IOException e) {
                throw new UncheckedIOException("Unable to read the GraphQL schema file " + location, e);
            }
        }
        return registry;
    }

    private static List<String> indexedLocations(ClassLoader classLoader) {
        Set<String> locations = new LinkedHashSet<>();
        try {
            Enumeration<URL> indexes = classLoader.getResources(SCHEMA_INDEX);
            while (indexes.hasMoreElements()) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(indexes.nextElement().openStream(), StandardCharsets.UTF_8))) {
                    reader.lines()
                            .map(String::trim)
                            .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                            .forEach(line -> locations.add(CLASSPATH + line));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + SCHEMA_INDEX, e);
        }
        return List.copyOf(locations);
    }
}
