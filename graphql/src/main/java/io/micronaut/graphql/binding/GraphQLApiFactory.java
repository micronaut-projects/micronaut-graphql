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
import graphql.GraphQLError;
import graphql.language.EnumTypeDefinition;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.OperationTypeDefinition;
import graphql.language.SDLDefinition;
import graphql.language.TypeDefinition;
import graphql.language.UnionTypeDefinition;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetcherFactory;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLScalarType;
import graphql.schema.SingletonPropertyDataFetcher;
import graphql.schema.idl.NoopWiringFactory;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.ScalarInfo;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.TypeRuntimeWiring;
import graphql.schema.idl.errors.SchemaProblem;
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
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.MicronautBeanPropertyDataFetcher;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.GraphQLName;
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
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.function.Supplier;
import java.util.stream.Collectors;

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
    private static final Logger LOG = LoggerFactory.getLogger(GraphQLApiFactory.class);
    private static final String ALIASES = GraphQLSchemaConfiguration.PREFIX + ".scalars.aliases";
    private static final String QUERY = "query";
    private static final String MUTATION = "mutation";
    private static final String SUBSCRIPTION = "subscription";

    /**
     * @param beanContext         the bean context
     * @param resourceResolver    resolves the SDL files
     * @param configuration       the schema configuration
     * @param registryConfigurers the type definition registry configurers
     * @param scalarProviders     providers of custom scalar types
     * @param fieldDecorators     decorators applied to annotated resolver field data fetchers
     * @param configurers         the runtime wiring configurers
     * @param schemaFactory       optional executable schema factory (for example for Apollo Federation)
     * @param conversionService   converts arguments
     * @param rolesResolver       finds the roles of a request's user, for access annotations
     * @return the GraphQL instance
     */
    @Inject
    @Singleton
    @Requires(missingBeans = GraphQL.class)
    GraphQL graphQL(BeanContext beanContext,
                    ResourceResolver resourceResolver,
                    GraphQLSchemaConfiguration configuration,
                    List<TypeDefinitionRegistryConfigurer> registryConfigurers,
                    List<GraphQLScalarProvider> scalarProviders,
                    List<GraphQLFieldDecorator> fieldDecorators,
                    List<RuntimeWiringConfigurer> configurers,
                    @Nullable ExecutableSchemaFactory schemaFactory,
                    ConversionService conversionService,
                    @Nullable GraphQLRolesResolver rolesResolver) {
        ClassLoader classLoader = beanContext.getClassLoader();
        List<GraphQLModules> modules = GraphQLModules.load(classLoader);
        TypeDefinitionRegistry registry = typeDefinitions(classLoader, modules, resourceResolver, configuration, !registryConfigurers.isEmpty());
        for (TypeDefinitionRegistryConfigurer configurer : ordered(registryConfigurers)) {
            configurer.configure(registry);
        }
        if (isEmpty(registry)) {
            throw noSchema();
        }
        // reads the fields that the processor bound to properties from them, unless a configurer
        // gives the wiring a default data fetcher of its own
        DataFetcherFactory<Object> defaultDataFetcher = MicronautBeanPropertyDataFetcher.factory(
                modules.stream().flatMap(module -> module.fieldProperties().stream()).toList(), rolesResolver);
        RuntimeWiring.Builder wiring = RuntimeWiring.newRuntimeWiring()
                .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().defaultDataFetcher(defaultDataFetcher));
        // sets the constructor parameters and properties that the processor bound input fields to
        InputConverter converter = new InputConverter(conversionService,
                InputConverter.boundProperties(modules.stream().flatMap(module -> module.inputProperties().stream()).toList()));
        // the object types of the classes that the modules recorded, for this schema
        ClassNameTypeResolver typeResolver = ClassNameTypeResolver.of(modules);
        ResolverBinder resolverBinder = new ResolverBinder(beanContext, configuration, converter,
                rootTypes(registry), rolesResolver, wiring, ordered(fieldDecorators), typeResolver);
        resolverBinder.bind(modules);
        wireRenamedEnumValues(modules, registry, wiring);
        wireAbstractTypes(registry, typeResolver, wiring);
        // a configurer can replace what is wired above, which the builder refuses in its strict mode
        wiring.strictMode(false);
        for (RuntimeWiringConfigurer configurer : ordered(configurers)) {
            configurer.configure(wiring);
        }
        wireScalars(registry, effectiveScalars(configuration.getScalars(), scalarProviders), wiring);
        RuntimeWiring runtimeWiring = buildWiring(wiring, defaultDataFetcher);
        if (schemaFactory == null) {
            checkRenamedScalars(registry, runtimeWiring, configuration.getScalars());
        }
        if (configuration.isCheckUnwiredDirectives() && schemaFactory == null) {
            SchemaDirectiveCheck.check(registry, runtimeWiring, configuration.getInertDirectives());
        }
        if (configuration.isCheckDataLoaders()) {
            checkDataLoaders(beanContext, resolverBinder.requiredDataLoaders());
        }
        GraphQLSchema schema = schemaFactory != null
                ? schemaFactory.build(registry, runtimeWiring)
                : new SchemaGenerator().makeExecutableSchema(registry, runtimeWiring);
        return GraphQL.newGraphQL(schema).build();
    }

    private static <T> List<T> ordered(List<T> beans) {
        List<T> ordered = new ArrayList<>(beans);
        OrderUtil.sort(ordered);
        return ordered;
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

    private static void wireAbstractTypes(TypeDefinitionRegistry registry, ClassNameTypeResolver typeResolver, RuntimeWiring.Builder wiring) {
        for (TypeDefinition<?> type : registry.types().values()) {
            if (type instanceof InterfaceTypeDefinition || type instanceof UnionTypeDefinition) {
                wiring.type(TypeRuntimeWiring.newTypeWiring(type.getName()).typeResolver(typeResolver));
            }
        }
    }

    /**
     * Wires the scalars of the schema that no configurer wired, and warns of each that only the
     * order of the beans chose.
     */
    static void wireScalars(TypeDefinitionRegistry registry, EffectiveScalars scalars, RuntimeWiring.Builder wiring) {
        Map<String, GraphQLScalarType> configured = wiring.build().getScalars();
        for (String name : registry.scalars().keySet()) {
            GraphQLScalarType scalar = scalars.types().get(name);
            if (scalar != null && !configured.containsKey(name)) {
                wiring.scalar(scalar);
                warnOfTie(name, scalars.provided().getOrDefault(name, List.of()));
            }
        }
    }

    /**
     * Warns of a scalar that a provider of the same order as the one that wins gives another
     * instance of, so that the order of the beans decides which one is used.
     *
     * @param name     the name of the scalar
     * @param provided what the providers give for it, the one that is used last
     */
    private static void warnOfTie(String name, List<ProvidedScalar> provided) {
        if (provided.isEmpty()) {
            return;
        }
        ProvidedScalar used = provided.getLast();
        for (ProvidedScalar other : provided) {
            if (other.scalar() != used.scalar() && other.provider().getOrder() == used.provider().getOrder()) {
                String winner = used.provider().getClass().getName();
                LOG.warn("The GraphQLScalarProvider beans {} and {} have the same order and both provide the scalar '{}':"
                                + " the one of {} is used. Give one of them a higher precedence, which is a lower getOrder().",
                        winner, other.provider().getClass().getName(), name, winner);
            }
        }
    }

    /**
     * Says why a scalar that the schema declares under the name of a built-in scalar has no
     * implementation: an alias renames the built-in when the application runs, after the schema,
     * written by hand or generated at compile time, has named it.
     */
    private static void checkRenamedScalars(TypeDefinitionRegistry registry, RuntimeWiring wiring,
                                            GraphQLSchemaConfiguration.ScalarsConfiguration configuration) {
        // a subclass of NoopWiringFactory provides what it overrides
        if (wiring.getWiringFactory().getClass() != NoopWiringFactory.class) {
            // the factory may provide the scalar
            return;
        }
        configuration.getAliases().forEach((name, alias) -> {
            // a disabled scalar has no implementation under its alias either
            if (!configuration.getDisabled().contains(name) && registry.scalars().containsKey(name) && !wiring.getScalars().containsKey(name)) {
                throw new ConfigurationException(("The GraphQL schema declares the scalar '%1$s', but %3$s.%1$s renames the built-in"
                        + " scalar to '%2$s'. A schema generated from classes needs the name at compile time too: set the annotation"
                        + " processor option micronaut.graphql.schema.scalars, such as java.time.LocalDate=LocalDate. An SDL file"
                        + " declares 'scalar %2$s' itself.").formatted(name, alias.strip(), ALIASES));
            }
        });
    }

    private static RuntimeWiring buildWiring(RuntimeWiring.Builder wiring, DataFetcherFactory<Object> defaultDataFetcher) {
        RuntimeWiring runtimeWiring = wiring.build();
        GraphQLCodeRegistry codeRegistry = runtimeWiring.getCodeRegistry();
        if (GraphQLCodeRegistry.newCodeRegistry(codeRegistry).getDefaultDataFetcherFactory() != SingletonPropertyDataFetcher.singletonFactory()) {
            return runtimeWiring;
        }
        // a configurer replaced the code registry without choosing a default data fetcher:
        // GraphQL Java's own, which a new code registry has, is not a choice
        return wiring.codeRegistry(GraphQLCodeRegistry.newCodeRegistry(codeRegistry).defaultDataFetcher(defaultDataFetcher)).build();
    }

    /**
     * Resolves the effective scalar types from built-in scalars (honouring disabled names and
     * aliases) and ordered {@link GraphQLScalarProvider} beans. Providers override built-in
     * scalars, and among providers the lowest {@link io.micronaut.core.order.Ordered#getOrder()}
     * wins. Each provider is asked for its scalars once.
     */
    static EffectiveScalars effectiveScalars(GraphQLSchemaConfiguration.ScalarsConfiguration configuration,
                                             List<GraphQLScalarProvider> scalarProviders) {
        checkAliases(configuration.getAliases());
        Map<String, GraphQLScalarType> scalars = builtInScalars(configuration);
        Map<String, List<ProvidedScalar>> byName = new HashMap<>();
        // in reverse order so the highest-precedence provider (lowest order) wins
        for (GraphQLScalarProvider provider : ordered(scalarProviders).reversed()) {
            Collection<GraphQLScalarType> provided = provider.getScalars();
            if (provided != null) {
                Map<String, GraphQLScalarType> own = new LinkedHashMap<>();
                provided.stream().filter(Objects::nonNull).forEach(scalar -> own.put(scalar.getName(), scalar));
                own.forEach((name, scalar) -> byName.computeIfAbsent(name, n -> new ArrayList<>()).add(new ProvidedScalar(provider, scalar)));
                scalars.putAll(own);
            }
        }
        return new EffectiveScalars(scalars, byName);
    }

    private static void checkAliases(Map<String, String> aliases) {
        aliases.forEach((builtInName, alias) -> {
            if (!BuiltInScalars.SCALARS.containsKey(builtInName)) {
                throw new ConfigurationException("Unknown built-in GraphQL scalar '%s' in %s. Known built-in scalars are: %s".formatted(
                        builtInName, ALIASES, String.join(", ", new TreeSet<>(BuiltInScalars.SCALARS.keySet()))));
            }
            if (alias == null || alias.isBlank()) {
                throw new ConfigurationException("Alias for built-in GraphQL scalar '%s' in %s must not be blank".formatted(builtInName, ALIASES));
            }
        });
    }

    /**
     * @return the built-in scalars that are not disabled, by their names or aliases
     */
    private static Map<String, GraphQLScalarType> builtInScalars(GraphQLSchemaConfiguration.ScalarsConfiguration configuration) {
        Map<String, GraphQLScalarType> scalars = new LinkedHashMap<>();
        for (Map.Entry<String, GraphQLScalarType> entry : BuiltInScalars.SCALARS.entrySet()) {
            String name = entry.getKey();
            if (configuration.getDisabled().contains(name)) {
                continue;
            }
            String alias = configuration.getAliases().get(name);
            GraphQLScalarType scalar = entry.getValue();
            if (alias != null && !alias.equals(name)) {
                scalar = GraphQLScalarType.newScalar(scalar).name(alias.strip()).build();
            }
            if (scalars.putIfAbsent(scalar.getName(), scalar) != null) {
                throw new ConfigurationException("Multiple built-in GraphQL scalars are mapped to '%s' in %s".formatted(scalar.getName(), ALIASES));
            }
        }
        return scalars;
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
        return new BatchedFieldsRegistrar();
    }

    /**
     * Checks at startup that resolver {@code DataLoader} parameters correspond to registered
     * loaders when no custom {@link DataLoaderRegistry} bean is present.
     */
    static void checkDataLoaders(BeanContext beanContext, Map<String, Set<String>> requiredDataLoaders) {
        if (requiredDataLoaders.isEmpty() || beanContext.containsBean(DataLoaderRegistry.class)) {
            return;
        }
        List<DataLoaderRegistrar> registrars = beanContext.getBeansOfType(DataLoaderRegistrar.class).stream()
                .filter(registrar -> !(registrar instanceof BatchedFieldsRegistrar))
                .toList();
        if (registrars.isEmpty()) {
            throw new ConfigurationException("GraphQL resolver methods declare DataLoader parameters that have no DataLoaderRegistrar"
                    + " or DataLoaderRegistry bean registered: " + formatRequiredDataLoaders(requiredDataLoaders)
                    + ". Register a DataLoaderRegistrar or DataLoaderRegistry bean, or disable this check with "
                    + GraphQLSchemaConfiguration.PREFIX + ".check-data-loaders=false");
        }
        Set<String> available = new TreeSet<>();
        boolean allDeclared = true;
        for (DataLoaderRegistrar registrar : registrars) {
            Set<String> names = registrar.getDataLoaderNames();
            if (names == null || names.isEmpty()) {
                allDeclared = false;
                break;
            }
            available.addAll(names);
        }
        if (!allDeclared) {
            return;
        }
        Map<String, Set<String>> missing = new TreeMap<>();
        requiredDataLoaders.forEach((name, coordinates) -> {
            if (!available.contains(name)) {
                missing.put(name, coordinates);
            }
        });
        if (!missing.isEmpty()) {
            throw new ConfigurationException("GraphQL resolver methods declare DataLoader parameters that are not registered: "
                    + formatRequiredDataLoaders(missing) + ". Registered DataLoaders are: " + String.join(", ", available)
                    + ". Register the missing loaders in a DataLoaderRegistrar bean (and include them in getDataLoaderNames()),"
                    + " or disable this check with " + GraphQLSchemaConfiguration.PREFIX + ".check-data-loaders=false");
        }
    }

    private static String formatRequiredDataLoaders(Map<String, Set<String>> loaders) {
        return loaders.entrySet().stream()
                .map(entry -> "'" + entry.getKey() + "' (" + String.join(", ", entry.getValue()) + ")")
                .collect(Collectors.joining(", "));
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
            Map.of(QUERY, "Query", MUTATION, "Mutation", SUBSCRIPTION, "Subscription").forEach((operation, name) -> {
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
        return typeDefinitions(classLoader, GraphQLModules.load(classLoader), resourceResolver, configuration, hasConfigurers);
    }

    /**
     * The definitions of the schema: those of the SDL files that the modules were compiled with,
     * built by the classes that the annotation processor generated, or else parsed from the
     * locations that the configuration names or from the default SDL file.
     */
    static TypeDefinitionRegistry typeDefinitions(ClassLoader classLoader,
                                                  List<GraphQLModules> modules,
                                                  ResourceResolver resourceResolver,
                                                  GraphQLSchemaConfiguration configuration,
                                                  boolean hasConfigurers) {
        List<String> locations = configuration.getLocations();
        if (locations.isEmpty()) {
            if (configuration.isCheckFiles()) {
                SchemaFilesCheck.check(classLoader, modules);
            }
            if (modules.stream().anyMatch(module -> !module.files().isEmpty())) {
                return moduleDefinitions(modules);
            }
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
            registry.merge(parse(parser, resourceResolver, location));
        }
        return registry;
    }

    private static TypeDefinitionRegistry parse(SchemaParser parser, ResourceResolver resourceResolver, String location) {
        InputStream stream = resourceResolver.getResourceAsStream(location)
                .orElseThrow(() -> new ConfigurationException("The GraphQL schema file " + location + " does not exist"));
        try (Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return parser.parse(reader);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read the GraphQL schema file " + location, e);
        }
    }

    /**
     * Merges the definitions of the SDL files that the modules were compiled with, which their
     * generated classes build: a file that several modules were compiled with once.
     */
    private static TypeDefinitionRegistry moduleDefinitions(List<GraphQLModules> modules) {
        TypeDefinitionRegistry registry = new TypeDefinitionRegistry();
        Set<GraphQLModules.SchemaFile> merged = new HashSet<>();
        for (GraphQLModules module : modules) {
            SDLDefinition<?>[][] definitions = null;
            for (int i = 0; i < module.files().size(); i++) {
                if (merged.add(module.files().get(i))) {
                    if (definitions == null) {
                        definitions = module.generated().definitions();
                    }
                    registry.merge(registry(definitions[i]));
                }
            }
        }
        return registry;
    }

    /**
     * @return the registry of the definitions of an SDL file, as the parser of the file builds it
     */
    private static TypeDefinitionRegistry registry(SDLDefinition<?>[] definitions) {
        TypeDefinitionRegistry registry = new TypeDefinitionRegistry();
        List<GraphQLError> errors = new ArrayList<>();
        for (SDLDefinition<?> definition : definitions) {
            registry.add(definition).ifPresent(errors::add);
        }
        if (!errors.isEmpty()) {
            throw new SchemaProblem(errors);
        }
        return registry;
    }

    /**
     * Maps each enum value whose Java constant has another name to that constant's name.
     * GraphQL Java then converts a value of the enum to the constant's name, which arguments are
     * converted from, and serializes a constant by finding the value whose name it has.
     */
    static void wireRenamedEnumValues(List<GraphQLModules> modules, TypeDefinitionRegistry registry, RuntimeWiring.Builder wiring) {
        Map<String, Map<String, String>> constants = new HashMap<>();
        List<String> lines = new ArrayList<>();
        for (GraphQLModules module : modules) {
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
     * Binds the resolver methods of the {@link GraphQLApi} beans: those that the generated class of
     * a module lists, and else those found by scanning the executable methods of a bean, such as
     * one compiled without the annotation processor.
     */
    static final class ResolverBinder {

        private final BeanContext beanContext;
        private final GraphQLSchemaConfiguration configuration;
        private final InputConverter converter;
        private final Map<String, String> rootTypes;
        private final @Nullable GraphQLRolesResolver rolesResolver;
        private final RuntimeWiring.Builder wiring;
        private final List<GraphQLFieldDecorator> fieldDecorators;
        private final ClassNameTypeResolver typeResolver;
        private final @Nullable BatchPartialResults batchPartialResults;
        private final Map<String, BoundMethod> bound = new HashMap<>();
        private final Map<String, Set<String>> requiredDataLoaders = new TreeMap<>();

        /**
         * @param beanContext   the bean context
         * @param configuration the schema configuration
         * @param converter     converts arguments
         * @param rootTypes     the root type of each operation kind
         * @param rolesResolver finds the roles of a request's user, for access annotations
         * @param wiring        the runtime wiring that the data fetchers are added to
         * @param typeResolver  names the GraphQL type of the source class of a scanned {@code @Field} method
         */
        ResolverBinder(BeanContext beanContext, GraphQLSchemaConfiguration configuration, InputConverter converter,
                       Map<String, String> rootTypes, @Nullable GraphQLRolesResolver rolesResolver, RuntimeWiring.Builder wiring) {
            this(beanContext, configuration, converter, rootTypes, rolesResolver, wiring, List.of(), ClassNameTypeResolver.of(List.of()));
        }

        /**
         * @param beanContext     the bean context
         * @param configuration   the schema configuration
         * @param converter       converts arguments
         * @param rootTypes       the root type of each operation kind
         * @param rolesResolver   finds the roles of a request's user, for access annotations
         * @param wiring          the runtime wiring that the data fetchers are added to
         * @param fieldDecorators ordered decorators applied to bound field data fetchers
         */
        ResolverBinder(BeanContext beanContext, GraphQLSchemaConfiguration configuration, InputConverter converter,
                       Map<String, String> rootTypes, @Nullable GraphQLRolesResolver rolesResolver, RuntimeWiring.Builder wiring,
                       List<GraphQLFieldDecorator> fieldDecorators) {
            this(beanContext, configuration, converter, rootTypes, rolesResolver, wiring, fieldDecorators, ClassNameTypeResolver.of(List.of()));
        }

        /**
         * @param beanContext     the bean context
         * @param configuration   the schema configuration
         * @param converter       converts arguments
         * @param rootTypes       the root type of each operation kind
         * @param rolesResolver   finds the roles of a request's user, for access annotations
         * @param wiring          the runtime wiring that the data fetchers are added to
         * @param fieldDecorators ordered decorators applied to bound field data fetchers
         * @param typeResolver    names the GraphQL type of the source class of a scanned {@code @Field} method
         */
        ResolverBinder(BeanContext beanContext, GraphQLSchemaConfiguration configuration, InputConverter converter,
                       Map<String, String> rootTypes, @Nullable GraphQLRolesResolver rolesResolver, RuntimeWiring.Builder wiring,
                       List<GraphQLFieldDecorator> fieldDecorators, ClassNameTypeResolver typeResolver) {
            this.beanContext = beanContext;
            this.configuration = configuration;
            this.converter = converter;
            this.rootTypes = rootTypes;
            this.rolesResolver = rolesResolver;
            this.wiring = wiring;
            this.fieldDecorators = List.copyOf(fieldDecorators);
            this.typeResolver = typeResolver;
            this.batchPartialResults = beanContext.findBean(BatchPartialResults.class).orElse(null);
        }

        Map<String, Set<String>> requiredDataLoaders() {
            return requiredDataLoaders;
        }

        /**
         * @param modules the modules on the classpath
         * @return the beans whose resolver methods were found by scanning them
         */
        List<BeanDefinition<?>> bind(List<GraphQLModules> modules) {
            List<BeanDefinition<?>> scanned = new ArrayList<>();
            Map<String, List<GeneratedResolver>> generated = generatedResolvers(modules);
            for (BeanDefinition<Object> definition : resolverDefinitions()) {
                Supplier<Object> bean = beanSupplier(definition);
                List<GeneratedResolver> resolvers = generated.get(beanType(definition).getName());
                if (resolvers == null || !bindGenerated(definition, bean, resolvers)) {
                    scan(definition, bean);
                    scanned.add(definition);
                }
            }
            return scanned;
        }

        /**
         * @return the resolver methods of each {@code @GraphQLApi} class that a module compiled, by
         * its name: none for a class without any
         */
        private static Map<String, List<GeneratedResolver>> generatedResolvers(List<GraphQLModules> modules) {
            Map<String, List<GeneratedResolver>> generated = new HashMap<>();
            Set<String> seen = new HashSet<>();
            for (GraphQLModules module : modules) {
                GeneratedGraphQLModule definitions = module.generated();
                for (String api : definitions.apis()) {
                    generated.putIfAbsent(api, new ArrayList<>());
                }
                for (GeneratedResolver resolver : definitions.resolvers()) {
                    String key = resolver.beanType() + "#" + resolver.method() + Arrays.toString(resolver.parameterTypes())
                            + "|" + resolver.operation() + "|" + resolver.typeName() + "." + resolver.field();
                    if (seen.add(key)) {
                        generated.computeIfAbsent(resolver.beanType(), type -> new ArrayList<>()).add(resolver);
                    }
                }
            }
            return generated;
        }

        /**
         * @return the definitions of the {@code @GraphQLApi} beans: of a bean with a proxy, only that of
         * the proxy, since both have its resolver methods
         */
        private List<BeanDefinition<Object>> resolverDefinitions() {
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

        /**
         * @return the class of a bean: that which its proxy extends, if it has one
         */
        private static Class<?> beanType(BeanDefinition<?> definition) {
            return definition instanceof ProxyBeanDefinition<?> proxy ? proxy.getTargetType() : definition.getBeanType();
        }

        private Supplier<Object> beanSupplier(BeanDefinition<Object> definition) {
            return definition.isSingleton()
                    ? SupplierUtil.memoized(() -> beanContext.getBean(definition))
                    : () -> beanContext.getBean(definition);
        }

        /**
         * Binds the resolver methods of a bean that the generated class of its module lists.
         *
         * @return whether each of them is an executable method of the bean, which it is unless the
         * class changed since the module compiled
         */
        private boolean bindGenerated(BeanDefinition<?> definition, Supplier<Object> bean, List<GeneratedResolver> resolvers) {
            if (resolvers.isEmpty()) {
                return true;
            }
            Map<String, List<ExecutableMethod<?, ?>>> methods = new HashMap<>();
            for (ExecutableMethod<?, ?> method : definition.getExecutableMethods()) {
                methods.computeIfAbsent(method.getMethodName(), name -> new ArrayList<>(1)).add(method);
            }
            List<ExecutableMethod<?, ?>> found = new ArrayList<>(resolvers.size());
            Set<ExecutableMethod<?, ?>> matched = new HashSet<>(resolvers.size());
            for (GeneratedResolver resolver : resolvers) {
                ExecutableMethod<?, ?> method = find(methods.get(resolver.method()), resolver.parameterTypes());
                if (method == null) {
                    return false;
                }
                found.add(method);
                matched.add(method);
            }
            // Fall back to scanning if the bean has resolver methods added since the module index was compiled
            for (ExecutableMethod<?, ?> method : definition.getExecutableMethods()) {
                if (!matched.contains(method) && !bindings(method).isEmpty()) {
                    return false;
                }
            }
            for (int i = 0; i < resolvers.size(); i++) {
                GeneratedResolver resolver = resolvers.get(i);
                ExecutableMethod<?, ?> method = found.get(i);
                String operation = resolver.operation();
                String typeName = operation != null ? rootType(method, rootTypes, operation) : resolver.typeName();
                bind(bean, new BoundMethod(method, definition), typeName, resolver.field(), SUBSCRIPTION.equals(operation),
                        resolver.sourceArgument(), resolver.batched());
            }
            return true;
        }

        private static @Nullable ExecutableMethod<?, ?> find(@Nullable List<ExecutableMethod<?, ?>> candidates, String[] parameterTypes) {
            if (candidates == null) {
                return null;
            }
            // the parameters are compared even when the bean has one method of the name: they may
            // have changed since the module compiled
            for (ExecutableMethod<?, ?> candidate : candidates) {
                Class<?>[] types = candidate.getArgumentTypes();
                if (types.length != parameterTypes.length) {
                    continue;
                }
                boolean matches = true;
                for (int i = 0; i < types.length && matches; i++) {
                    matches = types[i].getTypeName().equals(parameterTypes[i]);
                }
                if (matches) {
                    return candidate;
                }
            }
            return null;
        }

        /**
         * Binds the resolver methods of a bean found by their annotations.
         */
        private void scan(BeanDefinition<?> definition, Supplier<Object> bean) {
            for (ExecutableMethod<?, ?> method : definition.getExecutableMethods()) {
                for (Class<? extends Annotation> annotation : bindings(method)) {
                    String typeName = typeName(method, annotation);
                    String fieldName = method.stringValue(annotation).filter(s -> !s.isEmpty()).orElse(method.getMethodName());
                    // the root field of a method that is also a @Field takes the source as an argument
                    boolean sourceArgument = annotation != Field.class && method.hasStereotype(Field.class);
                    boolean batched = method.hasAnnotation(Batched.class) && !sourceArgument;
                    bind(bean, new BoundMethod(method, definition), typeName, fieldName, annotation == Subscription.class,
                            sourceArgument, batched);
                }
            }
        }

        private void bind(Supplier<Object> bean,
                          BoundMethod boundMethod,
                          String typeName,
                          String fieldName,
                          boolean subscription,
                          boolean sourceArgument,
                          boolean batched) {
            String coordinate = typeName + "." + fieldName;
            BoundMethod previous = bound.put(coordinate, boundMethod);
            if (previous != null) {
                throw new ConfigurationException("The field " + coordinate + " is resolved by both "
                        + previous.describe() + " and " + boundMethod.describe());
            }
            ExecutableMethod<?, ?> executableMethod = boundMethod.method();
            for (Argument<?> arg : executableMethod.getArguments()) {
                if (arg.getType() == DataLoader.class) {
                    String loaderName = arg.getAnnotationMetadata().stringValue(io.micronaut.graphql.annotation.Argument.class)
                            .filter(s -> !s.isEmpty())
                            .or(() -> arg.getAnnotationMetadata().stringValue(GraphQLName.class).filter(s -> !s.isEmpty()))
                            .orElse(arg.getName());
                    requiredDataLoaders.computeIfAbsent(loaderName, ignored -> new TreeSet<>()).add(coordinate);
                }
            }
            @SuppressWarnings("unchecked")
            ResolverMethod method = new ResolverMethod((ExecutableMethod<Object, Object>) executableMethod, bean,
                    executor(beanContext, configuration, executableMethod, subscription));
            DataFetcher<?> resolver = batched
                    ? new BatchedDataFetcher(coordinate, method, converter, batchPartialResults)
                    : new ResolverDataFetcher(method, converter, subscription, sourceArgument);
            if (!fieldDecorators.isEmpty()) {
                GraphQLFieldDescriptor descriptor = new GraphQLFieldDescriptor(typeName, fieldName, executableMethod, subscription, batched);
                // Iterate in reverse order so the decorator with the lowest getOrder() wraps outermost.
                for (int i = fieldDecorators.size() - 1; i >= 0; i--) {
                    GraphQLFieldDecorator decorator = fieldDecorators.get(i);
                    resolver = Objects.requireNonNull(decorator.decorate(descriptor, resolver),
                            () -> "GraphQLFieldDecorator " + decorator.getClass().getName() + " returned null for field " + coordinate);
                }
            }
            DataFetcher<?> dataFetcher = secured(executableMethod, rolesResolver, resolver);
            wiring.type(typeName, builder -> builder.dataFetcher(fieldName, dataFetcher));
        }

        /**
         * @return the annotations a method is bound by: none, one, or both an operation and
         * {@code @Field}, for a root field that takes the source as an argument and the field of the
         * source's type
         */
        private static List<Class<? extends Annotation>> bindings(ExecutableMethod<?, ?> method) {
            List<Class<? extends Annotation>> annotations = new ArrayList<>(2);
            for (Class<? extends Annotation> annotation : List.of(Query.class, Mutation.class, Subscription.class, Field.class)) {
                if (method.hasStereotype(annotation)) {
                    annotations.add(annotation);
                }
            }
            return annotations;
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

        private String typeName(ExecutableMethod<?, ?> method, Class<? extends Annotation> annotation) {
            if (annotation == Query.class) {
                return rootType(method, rootTypes, QUERY);
            }
            if (annotation == Mutation.class) {
                return rootType(method, rootTypes, MUTATION);
            }
            if (annotation == Subscription.class) {
                return rootType(method, rootTypes, SUBSCRIPTION);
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

        private String sourceTypeName(ExecutableMethod<?, ?> method) {
            for (Argument<?> argument : method.getArguments()) {
                if (argument.getAnnotationMetadata().hasAnnotation(Source.class)) {
                    Class<?> type = argument.getType();
                    if (Collection.class.isAssignableFrom(type)) {
                        type = argument.getFirstTypeVariable().<Class<?>>map(Argument::getType).orElse(Object.class);
                    }
                    return typeResolver.typeName(type);
                }
            }
            throw new ConfigurationException("The @Field method " + describe(method) + " has no @Source parameter");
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
    }

    /**
     * Marker registrar enabling per-request {@link DataLoaderRegistry} creation for
     * {@link Batched} fields, whose loaders are created lazily by {@link BatchedDataFetcher}.
     */
    static final class BatchedFieldsRegistrar implements DataLoaderRegistrar {

        @Override
        public void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
            // The loaders are created on first use, see BatchedDataFetcher
        }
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
            return ResolverBinder.describe(method, ResolverBinder.beanType(definition));
        }
    }

    /**
     * @param types    the scalars to wire, by name
     * @param provided what the providers gave for each name, the one that is used last
     */
    record EffectiveScalars(Map<String, GraphQLScalarType> types, Map<String, List<ProvidedScalar>> provided) {
    }

    /**
     * @param provider the provider
     * @param scalar   the scalar that it gave
     */
    record ProvidedScalar(GraphQLScalarProvider provider, GraphQLScalarType scalar) {
    }
}
