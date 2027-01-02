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
import graphql.language.EnumTypeDefinition;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.OperationTypeDefinition;
import graphql.language.TypeDefinition;
import graphql.language.UnionTypeDefinition;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.ScalarInfo;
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
import io.micronaut.graphql.security.GraphQLRolesResolver;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.ProxyBeanDefinition;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.scheduling.annotation.ExecuteOn;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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

    private static final String DEFAULT_SCHEMA = "graphql/schema.graphqls";
    private static final String CLASSPATH = "classpath:";

    /**
     * @param beanContext        the bean context
     * @param resourceResolver   resolves the SDL files
     * @param configuration      the schema configuration
     * @param registryConfigurers the type definition registry configurers
     * @param configurers        the runtime wiring configurers
     * @param schemaFactory      optional executable schema factory (for example for Apollo Federation)
     * @param conversionService  converts arguments
     * @param rolesResolver      finds the roles of a request's user, for access annotations
     * @return the GraphQL instance
     */
    @Inject
    @Singleton
    @Requires(missingBeans = GraphQL.class)
    GraphQL graphQL(BeanContext beanContext,
                    ResourceResolver resourceResolver,
                    GraphQLSchemaConfiguration configuration,
                    List<TypeDefinitionRegistryConfigurer> registryConfigurers,
                    List<RuntimeWiringConfigurer> configurers,
                    @Nullable ExecutableSchemaFactory schemaFactory,
                    ConversionService conversionService,
                    @Nullable GraphQLRolesResolver rolesResolver) {
        TypeDefinitionRegistry registry = typeDefinitions(beanContext.getClassLoader(), resourceResolver, configuration, !registryConfigurers.isEmpty());
        if (!registryConfigurers.isEmpty()) {
            List<TypeDefinitionRegistryConfigurer> sortedRegistries = new ArrayList<>(registryConfigurers);
            OrderUtil.sort(sortedRegistries);
            for (TypeDefinitionRegistryConfigurer configurer : sortedRegistries) {
                configurer.configure(registry);
            }
        }
        if (isEmpty(registry)) {
            throw noSchema();
        }
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring();
        bindResolvers(beanContext, configuration, new InputConverter(conversionService), rootTypes(registry), rolesResolver, wiring);
        registry.scalars().forEach((name, scalar) -> {
            GraphQLScalarType builtIn = BuiltInScalars.SCALARS.get(name);
            if (builtIn != null) {
                wiring.scalar(builtIn);
            }
        });
        wireRenamedEnumValues(beanContext.getClassLoader(), registry, wiring);
        for (TypeDefinition<?> type : registry.types().values()) {
            if (type instanceof InterfaceTypeDefinition || type instanceof UnionTypeDefinition) {
                wiring.type(TypeRuntimeWiring.newTypeWiring(type.getName()).typeResolver(ClassNameTypeResolver.INSTANCE));
            }
        }
        // a configurer can replace what is wired above, which the builder refuses in its strict mode
        wiring.strictMode(false);
        List<RuntimeWiringConfigurer> sorted = new ArrayList<>(configurers);
        OrderUtil.sort(sorted);
        for (RuntimeWiringConfigurer configurer : sorted) {
            configurer.configure(wiring);
        }
        RuntimeWiring runtimeWiring = wiring.build();
        GraphQLSchema schema = schemaFactory != null
                ? schemaFactory.build(registry, runtimeWiring)
                : new SchemaGenerator().makeExecutableSchema(registry, runtimeWiring);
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
                               @Nullable GraphQLRolesResolver rolesResolver,
                               RuntimeWiring.Builder wiring) {
        Map<String, BoundMethod> bound = new HashMap<>();
        for (BeanDefinition<Object> definition : resolverDefinitions(beanContext)) {
            Supplier<Object> bean = beanSupplier(beanContext, definition);
            for (ExecutableMethod<?, ?> executableMethod : definition.getExecutableMethods()) {
                String typeName = typeName(executableMethod, rootTypes);
                if (typeName == null) {
                    continue;
                }
                String fieldName = fieldName(executableMethod);
                String coordinate = typeName + "." + fieldName;
                BoundMethod boundMethod = new BoundMethod(executableMethod, definition);
                BoundMethod previous = bound.put(coordinate, boundMethod);
                if (previous != null) {
                    throw new ConfigurationException("The field " + coordinate + " is resolved by both "
                            + previous.describe() + " and " + boundMethod.describe());
                }
                boolean subscription = executableMethod.hasStereotype(Subscription.class);
                @SuppressWarnings("unchecked")
                ResolverMethod method = new ResolverMethod((ExecutableMethod<Object, Object>) executableMethod, bean,
                        executor(beanContext, configuration, executableMethod, subscription));
                DataFetcher<?> resolver = executableMethod.hasAnnotation(Batched.class)
                        ? new BatchedDataFetcher(coordinate, method)
                        : new ResolverDataFetcher(method, converter, subscription);
                DataFetcher<?> dataFetcher = secured(executableMethod, rolesResolver, resolver);
                wiring.type(typeName, builder -> builder.dataFetcher(fieldName, dataFetcher));
            }
        }
    }

    /**
     * @return the definitions of the {@code @GraphQLApi} beans: of a bean with a proxy, only that of
     * the proxy, since both have its resolver methods
     */
    private static List<BeanDefinition<Object>> resolverDefinitions(BeanContext beanContext) {
        Collection<BeanDefinition<Object>> definitions = beanContext.getBeanDefinitions(Qualifiers.byStereotype(GraphQLApi.class));
        Set<Class<?>> proxiedTargets = new HashSet<>();
        for (BeanDefinition<Object> definition : definitions) {
            if (definition instanceof ProxyBeanDefinition<Object> proxy) {
                proxiedTargets.add(proxy.getTargetType());
            }
        }
        return definitions.stream()
                .filter(definition -> definition.isProxy() || !proxiedTargets.contains(definition.getBeanType()))
                .toList();
    }

    private static Supplier<Object> beanSupplier(BeanContext beanContext, BeanDefinition<Object> definition) {
        return definition.isSingleton()
                ? SupplierUtil.memoized(() -> beanContext.getBean(definition))
                : () -> beanContext.getBean(definition);
    }

    /**
     * Checks the access annotations of a resolver method, or of its bean, before it is called.
     */
    private static DataFetcher<?> secured(ExecutableMethod<?, ?> method,
                                          @Nullable GraphQLRolesResolver rolesResolver,
                                          DataFetcher<?> resolver) {
        AccessRule rule = AccessRule.of(method.getAnnotationMetadata()).orElse(null);
        if (rule == null || rule.permitAll()) {
            return resolver;
        }
        if (rolesResolver == null && !rule.denyAll()) {
            // the field would be open to anyone, unlike what the annotation says
            throw new ConfigurationException(AccessAnnotationCheck.noRolesResolver(method));
        }
        return new SecuredDataFetcher(rule, rolesResolver, resolver);
    }

    private static @Nullable String typeName(ExecutableMethod<?, ?> method, Map<String, String> rootTypes) {
        if (method.hasStereotype(Query.class)) {
            return rootType(method, rootTypes, "query");
        }
        if (method.hasStereotype(Mutation.class)) {
            return rootType(method, rootTypes, "mutation");
        }
        if (method.hasStereotype(Subscription.class)) {
            return rootType(method, rootTypes, "subscription");
        }
        if (!method.hasStereotype(Field.class)) {
            return null;
        }
        return method.stringValue(Field.class, "type").filter(s -> !s.isEmpty()).orElseGet(() -> sourceTypeName(method));
    }

    private static String rootType(ExecutableMethod<?, ?> method, Map<String, String> rootTypes, String operation) {
        String typeName = rootTypes.get(operation);
        if (typeName == null) {
            throw new ConfigurationException("The schema has no " + operation + " type for " + describe(method) + " to resolve a field of");
        }
        return typeName;
    }

    private static String describe(ExecutableMethod<?, ?> method) {
        return describe(method, method.getDeclaringType());
    }

    private static String describe(ExecutableMethod<?, ?> method, Class<?> type) {
        return method.getDescription(true) + " of " + type.getName();
    }

    /**
     * @return whether no type is defined, nor a scalar other than those of the GraphQL
     * specification, which every registry has
     */
    private static boolean isEmpty(TypeDefinitionRegistry registry) {
        return registry.types().isEmpty()
                && registry.objectTypeExtensions().isEmpty()
                && registry.schemaDefinition().isEmpty()
                && registry.scalars().keySet().stream().allMatch(ScalarInfo::isGraphqlSpecifiedScalar);
    }

    private static ConfigurationException noSchema() {
        return new ConfigurationException("No GraphQL schema was found for the @GraphQLApi beans. Add SDL files under"
                + " src/main/resources/graphql, or set " + GraphQLSchemaConfiguration.PREFIX + ".locations");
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
        throw new ConfigurationException("The @Field method " + describe(method) + " has no @Source parameter");
    }

    private static String fieldName(ExecutableMethod<?, ?> method) {
        for (Class<? extends java.lang.annotation.Annotation> annotation : List.of(Query.class, Mutation.class, Subscription.class, Field.class)) {
            if (method.hasStereotype(annotation)) {
                return method.stringValue(annotation).filter(s -> !s.isEmpty()).orElse(method.getMethodName());
            }
        }
        return method.getMethodName();
    }

    private static @Nullable Executor executor(BeanContext beanContext, GraphQLSchemaConfiguration configuration,
                                               ExecutableMethod<?, ?> method, boolean subscription) {
        String name = method.stringValue(ExecuteOn.class).orElse(null);
        if (name == null) {
            // a subscription method returns a stream, so it is only offloaded when it asks to be
            if (subscription || !configuration.isOffloadBlocking() || !ResolverMethod.blocks(method)) {
                return null;
            }
            name = configuration.getBlockingExecutor();
        }
        return beanContext.getBean(ExecutorService.class, Qualifiers.byName(name));
    }

    /**
     * The root type of each operation kind: those a schema definition and its extensions name,
     * or else the types with the conventional names.
     */
    static Map<String, String> rootTypes(TypeDefinitionRegistry registry) {
        Map<String, String> roots = new HashMap<>();
        if (registry.schemaDefinition().isPresent()) {
            for (OperationTypeDefinition operation : registry.schemaDefinition().get().getOperationTypeDefinitions()) {
                roots.put(operation.getName(), operation.getTypeName().getName());
            }
        } else {
            Map.of("query", "Query", "mutation", "Mutation", "subscription", "Subscription").forEach((operation, name) -> {
                if (registry.getTypeOrNull(name) != null) {
                    roots.put(operation, name);
                }
            });
        }
        // an extension adds operation types, to a schema definition or to the implicit one
        registry.getSchemaExtensionDefinitions().forEach(extension -> {
            for (OperationTypeDefinition operation : extension.getOperationTypeDefinitions()) {
                roots.put(operation.getName(), operation.getTypeName().getName());
            }
        });
        return roots;
    }

    static TypeDefinitionRegistry typeDefinitions(ClassLoader classLoader,
                                                          ResourceResolver resourceResolver,
                                                          GraphQLSchemaConfiguration configuration,
                                                          boolean hasConfigurers) {
        List<String> locations = configuration.getLocations();
        if (locations.isEmpty()) {
            List<GraphQLModules> modules = GraphQLModules.load(classLoader);
            if (configuration.isCheckFiles()) {
                SchemaFilesCheck.check(classLoader, modules);
            }
            locations = indexedLocations(modules);
        }
        if (locations.isEmpty() && resourceResolver.getResource(CLASSPATH + DEFAULT_SCHEMA).isPresent()) {
            locations = List.of(CLASSPATH + DEFAULT_SCHEMA);
        }
        if (locations.isEmpty() && !hasConfigurers) {
            throw noSchema();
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

    /**
     * @return the copies of the SDL files that the modules on the classpath were compiled with, a
     * file that several modules were compiled with once
     */
    static List<String> indexedLocations(ClassLoader classLoader) {
        return indexedLocations(GraphQLModules.load(classLoader));
    }

    private static List<String> indexedLocations(List<GraphQLModules> modules) {
        Map<GraphQLModules.SchemaFile, String> locations = new LinkedHashMap<>();
        for (GraphQLModules module : modules) {
            for (GraphQLModules.SchemaFile file : module.files()) {
                locations.putIfAbsent(file, CLASSPATH + module.copy(file));
            }
        }
        return List.copyOf(locations.values());
    }

    /**
     * Maps each enum value whose Java constant has another name to that constant's name.
     * GraphQL Java then converts a value of the enum to the constant's name, which arguments are
     * converted from, and serializes a constant by finding the value whose name it has.
     */
    static void wireRenamedEnumValues(ClassLoader classLoader, TypeDefinitionRegistry registry, RuntimeWiring.Builder wiring) {
        Map<String, Map<String, String>> constants = new HashMap<>();
        List<String> lines = new ArrayList<>();
        for (GraphQLModules module : GraphQLModules.load(classLoader)) {
            lines.addAll(module.enumValues());
        }
        for (String line : lines) {
            int dot = line.indexOf('.');
            int equals = line.indexOf('=');
            if (dot > 0 && equals > dot) {
                String enumName = line.substring(0, dot);
                String value = line.substring(dot + 1, equals);
                String constant = line.substring(equals + 1);
                String previous = constants.computeIfAbsent(enumName, name -> new HashMap<>()).putIfAbsent(value, constant);
                if (previous != null && !previous.equals(constant)) {
                    // modules compiled separately: each passed its own build
                    throw new ConfigurationException("The value " + value + " of the GraphQL enum " + enumName
                            + " is bound to the Java constant " + previous + " in one module and to " + constant
                            + " in another. Java enums bound to the same schema enum must use the same constant name for each value");
                }
            }
        }
        constants.forEach((enumName, values) -> {
            boolean renamed = values.entrySet().stream().anyMatch(entry -> !entry.getKey().equals(entry.getValue()));
            if (renamed && registry.getTypeOrNull(enumName) instanceof EnumTypeDefinition) {
                wiring.type(TypeRuntimeWiring.newTypeWiring(enumName).enumValues(name -> values.getOrDefault(name, name)));
            }
        });
    }

    /**
     * A resolver method of a bean, which its class may inherit: the class that declares the method
     * does not tell two such beans apart.
     *
     * @param method     the resolver method
     * @param definition the definition of the bean
     */
    private record BoundMethod(ExecutableMethod<?, ?> method, BeanDefinition<?> definition) {

        private String describe() {
            return GraphQLApiFactory.describe(method,
                    definition instanceof ProxyBeanDefinition<?> proxy ? proxy.getTargetType() : definition.getBeanType());
        }
    }
}
