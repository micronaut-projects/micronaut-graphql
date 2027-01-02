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
package io.micronaut.dev.graphql;

import graphql.GraphQL;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.WatchableBeanContext;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.env.DevelopmentActive;
import io.micronaut.context.reload.ClassChangeEvent;
import io.micronaut.context.reload.ReloadStrategy;
import io.micronaut.context.reload.ResourceKind;
import io.micronaut.context.watch.BeanDefinitionChange;
import io.micronaut.context.watch.ConfigurationChange;
import io.micronaut.context.watch.ReloadingConfigurationWatcher;
import io.micronaut.context.watch.ResourceChange;
import io.micronaut.core.annotation.Internal;
import io.micronaut.dev.graphql.compile.ChangedFilesCompiler;
import io.micronaut.dev.graphql.compile.SymbolicLinks;
import io.micronaut.graphql.GraphQLConfiguration;
import io.micronaut.graphql.GraphQLController;
import io.micronaut.graphql.GraphQLExecutionConfiguration;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLSchemaController;
import io.micronaut.graphql.GraphiQLController;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.binding.CompiledSchema;
import io.micronaut.graphql.binding.ExecutableSchemaFactory;
import io.micronaut.graphql.binding.GraphQLFieldDecorator;
import io.micronaut.graphql.binding.GraphQLScalarProvider;
import io.micronaut.graphql.binding.GraphQLSchemaConfiguration;
import io.micronaut.graphql.binding.RuntimeWiringConfigurer;
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer;
import io.micronaut.graphql.micrometer.GraphQLMetricsConfiguration;
import io.micronaut.graphql.persisted.PersistedDocumentsConfiguration;
import io.micronaut.graphql.tracing.GraphQLTracingConfiguration;
import io.micronaut.graphql.ws.GraphQLWsConfiguration;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Recreates the {@link GraphQL} bean, and what it is built from, in development mode when that changes. It exists only
 * in development mode, so nothing of it is on the path of a request.
 *
 * <ul>
 *     <li>A change of a schema file ({@code .graphqls}, {@code .graphql} or {@code .gqls}) that the application parses,
 *     among the resources the development runtime watches, recreates the schema beans and the {@link GraphQL} bean,
 *     which read the files when they are created.</li>
 *     <li>A change of a schema file that the annotation processor compiled into a module with {@link GraphQLApi} classes
 *     has the development runtime compile the sources again, which restarts the application with the new schema:
 *     recreated in place, the {@link GraphQL} bean would be built from the classes generated from the old file. When no
 *     restart follows, as when the build tool compiles the sources, a warning says that the module must be compiled.</li>
 *     <li>A definition of a {@link GraphQLApi} bean, or of one of the types that the schema is built from, such as
 *     {@link DataFetcher}, {@link RuntimeWiringConfigurer} or {@link TypeDefinitionRegistry}, registered or removed
 *     recreates the schema beans and the {@link GraphQL} bean, so that the next one is built from the current
 *     definitions.</li>
 *     <li>A class change applied in place that retires a classloader recreates the beans of those types too: they would
 *     hold, and run, classes of the retired generation.</li>
 *     <li>A change of the configuration under {@code graphql} recreates the {@link GraphQL} bean, which is built from
 *     it. A change of a switch that adds or removes an endpoint, or of configuration that the beans serving the requests
 *     read when they are created, asks for a restart instead.</li>
 *     <li>A change under {@code graphql.graphiql} recreates the GraphiQL controller, which renders its page once. The
 *     development router builds its whole route table again, at the current paths, when a controller is destroyed, so
 *     the next request is served by the new controller. A change of {@code graphql.path} or
 *     {@code graphql.graphiql.path} recreates the GraphQL and GraphiQL controllers the context holds, for the router to
 *     route at the new paths, and asks for a restart when it holds none.</li>
 * </ul>
 *
 * <p>The schema beans are the {@link TypeDefinitionRegistry}, {@link RuntimeWiring}, {@link GraphQLSchema} and
 * {@link GraphQLCodeRegistry} singletons the context holds. Each bean is recreated through
 * {@link WatchableBeanContext#recreate(Object)}, which destroys the beans that received it. Nothing is created that was
 * not created already: a bean nobody asked for yet is built from the current state when it is first asked for. In
 * development mode the {@link GraphQLExecutor} looks the {@link GraphQL} bean up for each operation, so the next request,
 * and the next operation of an open GraphQL over WebSocket connection, is executed by the new one; a subscription already
 * running keeps the publisher it was given.</p>
 *
 * <p>A bean held but kept, such as a singleton registered at runtime, needs a restart. The configuration watch asks
 * for one; the resource, definition and class change watches cannot, so they log a warning telling the developer to
 * restart.</p>
 *
 * <p>It holds the context only, never a GraphQL bean: a bean that received one is a dependent of it, which recreating
 * it would destroy along with its watches.</p>
 *
 * <p>It is outside the requirements of the GraphQL packages, so it also exists while {@code graphql.enabled} is false or
 * no {@link GraphQL} bean is defined yet, and asks for the restart that enables the endpoints.</p>
 *
 * @author graemerocher
 * @since 6.0.0
 */
@Internal
@Context
@DevelopmentActive
final class DevelopmentGraphQLReloader {

    /**
     * The extensions of GraphQL schema files.
     */
    private static final List<String> SCHEMA_EXTENSIONS = List.of(".graphqls", ".graphql", ".gqls");

    /**
     * The processor option that names the directory of the schema files of a module, {@code src/main/resources/graphql}
     * by default.
     */
    private static final String SCHEMA_DIRECTORY_OPTION = "micronaut.graphql.schema.dir";

    /**
     * The processor option that says whether a module has schema files, and its value for one whose files the processor
     * does not read, if it has any.
     */
    private static final String SCHEMA_MODE_OPTION = "micronaut.graphql.schema.mode";
    private static final String CODE_FIRST = "code-first";

    /**
     * The types the {@link GraphQL} bean is built from, besides the data fetchers.
     */
    private static final List<Class<?>> SCHEMA_TYPES = List.of(
        TypeDefinitionRegistry.class,
        RuntimeWiring.class,
        GraphQLSchema.class,
        GraphQLCodeRegistry.class
    );

    /**
     * The other types the {@link GraphQL} bean is built from, whose beans hold classes of the application.
     */
    private static final List<Class<?>> WIRING_TYPES = List.of(
        DataFetcher.class,
        TypeDefinitionRegistryConfigurer.class,
        GraphQLScalarProvider.class,
        GraphQLFieldDecorator.class,
        RuntimeWiringConfigurer.class,
        ExecutableSchemaFactory.class
    );

    /**
     * The properties that decide whether an endpoint exists: a change adds or removes a route only a new context has.
     */
    private static final String[] ROUTES = {
        GraphQLConfiguration.ENABLED_CONFIG,
        GraphQLConfiguration.GraphiQLConfiguration.ENABLED_CONFIG,
        GraphQLSchemaConfiguration.PRINTER_ENABLED_CONFIG
    };

    /**
     * The configuration that the beans serving the requests, such as the {@link GraphQLExecutor} and the handler of
     * GraphQL over WebSocket, copy when they are created. Creating those again would end the operations and the
     * connections they hold, as a restart does.
     */
    private static final String[] COPIED = {
        GraphQLExecutionConfiguration.PREFIX,
        PersistedDocumentsConfiguration.PREFIX,
        GraphQLConfiguration.PREFIX + "." + GraphQLWsConfiguration.PREFIX,
        GraphQLMetricsConfiguration.PREFIX,
        GraphQLTracingConfiguration.PREFIX
    };

    /**
     * The paths of the GraphQL and GraphiQL controllers.
     */
    private static final String[] PATHS = {
        GraphQLConfiguration.PATH_CONFIG,
        GraphQLConfiguration.PREFIX + "." + GraphQLConfiguration.GraphiQLConfiguration.PATH_CONFIG
    };

    /**
     * The controllers of the GraphQL endpoints.
     */
    private static final List<Class<?>> CONTROLLERS = List.of(GraphQLController.class, GraphQLSchemaController.class, GraphiQLController.class);

    /**
     * The configuration the GraphiQL page is rendered from.
     */
    private static final String GRAPHIQL = GraphQLConfiguration.PREFIX + "." + GraphQLConfiguration.GraphiQLConfiguration.PREFIX;

    /**
     * The start of the log reason of a configuration change.
     */
    private static final String CONFIGURATION_UNDER = "the configuration under ";

    /**
     * The end of a log reason.
     */
    private static final String CHANGED = " changed";

    private static final Logger LOG = LoggerFactory.getLogger(DevelopmentGraphQLReloader.class);

    private final BeanContext beanContext;
    private final @Nullable ChangedFilesCompiler schemaCompiler;
    /**
     * The resource roots of every kind, as the watches tell them.
     */
    private final Set<Path> roots = ConcurrentHashMap.newKeySet();
    private final SchemaLinks links = new SchemaLinks(DevelopmentGraphQLReloader::isSchemaFile);

    /**
     * @param beanContext The context, watched when it can be
     * @param schemaCompiler Has the development runtime compile a changed schema file, if a runtime runs the application
     */
    DevelopmentGraphQLReloader(BeanContext beanContext, @Nullable SchemaCompiler schemaCompiler) {
        this.beanContext = beanContext;
        this.schemaCompiler = schemaCompiler == null ? null : schemaCompiler.forFiles(this::warnIfStale);
        if (beanContext instanceof WatchableBeanContext watchable) {
            // the first batch is what the GraphQL bean was, or will be, built from: only what changes after it matters
            Stream.concat(WIRING_TYPES.stream(), SCHEMA_TYPES.stream()).forEach(type ->
                watchable.definitions(type).watch(change -> onDefinitionChange(change, type.getSimpleName())));
            watchable.definitions().stereotype(GraphQLApi.class).watch(change -> onDefinitionChange(change, "@GraphQLApi"));
            // every file, as a schema file may be a link to one of any extension, in a resource root of any kind
            for (ResourceKind kind : ResourceKind.values()) {
                watchable.resources(kind).watch(this::onResourceChange);
            }
            watchable.configuration(GraphQLConfiguration.PREFIX).watchReloading(this::onConfigurationChange);
            watchable.classChanges().watch(this::onClassChange);
        }
    }

    private void onDefinitionChange(BeanDefinitionChange<?> change, String type) {
        if (!change.initial() && (!change.added().isEmpty() || !change.removed().isEmpty())) {
            recreateOrWarn(false, type + " definitions changed");
        }
    }

    private void onResourceChange(ResourceChange change) {
        roots.addAll(change.roots());
        if (!change.initial()) {
            List<Path> resources = Stream.concat(change.changed().stream(), change.removed().stream()).toList();
            links.update(resources);
            List<Path> files = schemaFiles(resources);
            if (!files.isEmpty()) {
                onSchemaChange(files);
            }
        }
    }

    /**
     * @return Those of the changed resources that are schema files, or that a schema file is a symbolic link to
     */
    private List<Path> schemaFiles(List<Path> resources) {
        if (resources.stream().allMatch(DevelopmentGraphQLReloader::isSchemaFile)) {
            return resources;
        }
        Stream<Path> unwatched = unwatchedDirectories()
            .flatMap(directory -> SymbolicLinks.in(directory).stream())
            .filter(DevelopmentGraphQLReloader::isSchemaFile);
        Set<Path> targets = Stream.concat(links.in(roots).stream(), unwatched)
            .map(SymbolicLinks::follow)
            .collect(Collectors.toSet());
        return resources.stream()
            .filter(file -> isSchemaFile(file) || !targets.isEmpty() && targets.contains(SymbolicLinks.follow(file)))
            .toList();
    }

    /**
     * @return The schema directories whose links no watch tells of, which are looked through each time: they hold little
     * but schema files
     */
    private Stream<Path> unwatchedDirectories() {
        Set<Path> directories = optionDirectories();
        if (roots.stream().anyMatch(Files::isSymbolicLink)) {
            // those of the modules are in the resource roots, and watched in any other root
            directories = CompiledSchema.of(beanContext).map(this::schemaDirectories).orElse(directories);
        }
        return directories.stream().filter(directory -> !isWatched(directory));
    }

    /**
     * @return Whether the watches tell of what is in a directory: whether it is in a resource root, and neither the root
     * nor a directory on the way is a symbolic link, which they do not follow
     */
    private boolean isWatched(Path directory) {
        Path followed = SymbolicLinks.follow(directory);
        return roots.stream()
            .filter(root -> directory.startsWith(root) && !Files.isSymbolicLink(root))
            .anyMatch(root -> followed.equals(SymbolicLinks.follow(root).resolve(root.relativize(directory))));
    }

    private static boolean isSchemaFile(Path file) {
        return SCHEMA_EXTENSIONS.stream().anyMatch(file.toString()::endsWith);
    }

    private void onSchemaChange(List<Path> files) {
        CompiledSchema schema = CompiledSchema.of(beanContext).orElse(null);
        Set<Path> directories = schema == null ? Set.of() : schemaDirectories(schema);
        List<Path> compiled = schema == null ? List.of() : files.stream().filter(file -> isCompiled(schema, directories, file)).toList();
        if (compiled.isEmpty()) {
            recreateOrWarn(false, "the schema files " + files + CHANGED);
            return;
        }
        // built again now, the GraphQL bean would have the schema of the classes compiled from the old files
        if (compiled.size() < files.size() && !schema.isStale()) {
            recreateOrWarn(false, "the schema files " + files + CHANGED);
        }
        if (schemaCompiler == null) {
            warnIfStale(beanContext, compiled);
        } else {
            // even for a file with the content it was compiled with: undoing an edit that did not compile clears the failure
            LOG.info("Compiling the application again for the GraphQL schema files {}, which are compiled into its classes", compiled);
            schemaCompiler.compile(compiled);
        }
    }

    /**
     * @return The directories that the annotation processor may have read the schema files from: those of the modules in
     * each resource root, and those that the processor option names, if the development runtime runs the application. The
     * processor may record a file of the latter at another path than that in the resource root
     */
    private Set<Path> schemaDirectories(CompiledSchema schema) {
        Set<Path> directories = new LinkedHashSet<>(optionDirectories());
        for (String directory : schema.directories()) {
            roots.forEach(root -> directories.add(root.resolve(directory).normalize()));
        }
        return directories;
    }

    private Set<Path> optionDirectories() {
        return schemaCompiler == null ? Set.of() : schemaCompiler.directories(SCHEMA_DIRECTORY_OPTION, SCHEMA_MODE_OPTION, CODE_FIRST);
    }

    private boolean isCompiled(CompiledSchema schema, Set<Path> directories, Path file) {
        return directories.stream().anyMatch(directory -> !pathsIn(directory, file).isEmpty()) || roots.stream()
            .filter(file::startsWith)
            .anyMatch(root -> schema.contains(root.relativize(file).toString().replace(File.separatorChar, '/')));
    }

    /**
     * @return The paths by which the annotation processor reads a changed file of a schema directory: that of the file, if
     * it is a schema file in the directory, and those of the symbolic links there that lead to it
     */
    private static List<Path> pathsIn(Path directory, Path file) {
        return Stream.concat(Stream.of(file).filter(path -> path.startsWith(directory)), SymbolicLinks.to(file, directory).stream())
            .filter(DevelopmentGraphQLReloader::isSchemaFile)
            .distinct()
            .toList();
    }

    private static boolean isStale(CompiledSchema schema, Path file, Set<Path> directories) {
        return schema.isDeleted(file) || directories.stream()
            .anyMatch(directory -> pathsIn(directory, file).stream().anyMatch(path -> schema.isDeleted(path) || schema.isStale(directory, path)));
    }

    private void warnIfStale(BeanContext context, List<Path> compiled) {
        CompiledSchema schema = CompiledSchema.of(context).orElse(null);
        if (schema == null) {
            return;
        }
        Set<Path> directories = schemaDirectories(schema);
        if (schema.isStale() || compiled.stream().anyMatch(file -> isStale(schema, file, directories))) {
            LOG.warn("The GraphQL schema files {} are compiled into the application by the annotation processor, and the development"
                + " runtime did not compile their module: the application keeps serving the schema it was compiled with. Compile the"
                + " module with the build tool, with its schema directory declared as an input of the compilation", compiled);
        }
    }

    private ReloadingConfigurationWatcher.Outcome onConfigurationChange(ConfigurationChange change) {
        if (change.touchesAny(ROUTES)) {
            // a route the router built from the old value: only a new context has the routes the configuration asks for
            LOG.debug("A GraphQL endpoint was enabled or disabled: a restart applies it");
            return ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART;
        }
        if (change.touchesAny(COPIED)) {
            LOG.debug("The configuration that GraphQL requests are served with changed: a restart applies it");
            return ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART;
        }
        ReloadingConfigurationWatcher.Outcome routes;
        if (change.touchesAny(PATHS)) {
            // the development router builds its whole table again, at the current paths, once a controller is
            // destroyed: the GraphQL controllers the context holds are recreated for that, and the GraphiQL page, which
            // names both paths, is rendered again by the new controller
            routes = recreateTypes(CONTROLLERS, "a GraphQL endpoint moved");
            if (routes == ReloadingConfigurationWatcher.Outcome.IGNORED) {
                // no controller to recreate: the table keeps the routes at the old paths
                LOG.debug("A GraphQL endpoint moved before its controller was created: a restart applies it");
                return ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART;
            }
        } else if (change.touches(GRAPHIQL)) {
            // the controller renders the GraphiQL page once: a new one renders it from the new configuration, and the
            // development router, which builds its table again when a controller is destroyed, routes to the new one
            routes = recreateTypes(List.of(GraphiQLController.class), CONFIGURATION_UNDER + GRAPHIQL + CHANGED);
        } else {
            routes = ReloadingConfigurationWatcher.Outcome.IGNORED;
        }
        ReloadingConfigurationWatcher.Outcome graphQL = recreate(false, CONFIGURATION_UNDER + GraphQLConfiguration.PREFIX + CHANGED);
        return combine(routes, graphQL);
    }

    private static ReloadingConfigurationWatcher.Outcome combine(ReloadingConfigurationWatcher.Outcome first, ReloadingConfigurationWatcher.Outcome second) {
        if (first == ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART || second == ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART) {
            return ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART;
        }
        if (first == ReloadingConfigurationWatcher.Outcome.APPLIED || second == ReloadingConfigurationWatcher.Outcome.APPLIED) {
            return ReloadingConfigurationWatcher.Outcome.APPLIED;
        }
        return ReloadingConfigurationWatcher.Outcome.IGNORED;
    }

    private void onClassChange(ClassChangeEvent change) {
        // a restart builds a new context, with a new GraphQL bean
        if (change.strategy() != ReloadStrategy.RESTART && !change.retiredLoaders().isEmpty()) {
            recreateOrWarn(true, "a reload retired a classloader");
        }
    }

    /**
     * Recreates as {@link #recreate(boolean, String)} does, for a watch that cannot answer
     * {@link ReloadingConfigurationWatcher.Outcome#REQUIRES_RESTART}: only a configuration watch can ask the development
     * runtime for a restart. A bean that was held but kept, such as a {@link GraphQL} singleton registered at runtime,
     * keeps serving what it was built from, so the developer is told to restart.
     *
     * @param wiring Whether to recreate the {@link GraphQLApi} beans, the data fetchers and the configurers too
     * @param reason Why, for the log
     */
    private void recreateOrWarn(boolean wiring, String reason) {
        if (recreate(wiring, reason) == ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART) {
            LOG.warn("Could not recreate a GraphQL bean in place after {}: it keeps serving what it was built from until the application restarts", reason);
        }
    }

    /**
     * Recreates the schema beans and the {@link GraphQL} beans the context holds, and when asked the beans that wire
     * the schema. None is recreated while a schema file changed since it was compiled: the {@link GraphQL} bean, which
     * checks the files, could not be created, and the one held keeps serving until the module is compiled.
     *
     * @param wiring Whether to recreate the {@link GraphQLApi} beans, the data fetchers and the configurers too
     * @param reason Why, for the log
     * @return {@link ReloadingConfigurationWatcher.Outcome#IGNORED} when no such bean was held or the schema is stale,
     * {@link ReloadingConfigurationWatcher.Outcome#APPLIED} when they were recreated, and
     * {@link ReloadingConfigurationWatcher.Outcome#REQUIRES_RESTART} when they were held but kept, as by a context
     * that does not track bean dependencies
     */
    private ReloadingConfigurationWatcher.Outcome recreate(boolean wiring, String reason) {
        // taken first: recreating one destroys the beans that received it, as the graph records them
        List<Held> beans = new ArrayList<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (wiring) {
            for (BeanRegistration<?> registration : beanContext.getActiveBeanRegistrations(Qualifiers.byStereotype(GraphQLApi.class))) {
                if (registration.getBeanDefinition().isSingleton()) {
                    add(beans, seen, registration, registration.getBeanDefinition().getBeanType());
                }
            }
            WIRING_TYPES.forEach(type -> addActive(beans, seen, type));
        }
        SCHEMA_TYPES.forEach(type -> addActive(beans, seen, type));
        addActive(beans, seen, GraphQL.class);
        if (!beans.isEmpty() && CompiledSchema.of(beanContext).filter(schema -> !schema.isCreatable()).isPresent()) {
            LOG.warn("Not recreating the GraphQL bean after {}: a GraphQL schema file changed since it was compiled into the application."
                + " Compiling its module restarts the application with both changes", reason);
            return ReloadingConfigurationWatcher.Outcome.IGNORED;
        }
        return recreate(beans, reason);
    }

    /**
     * Recreates the beans of the given types the context holds.
     *
     * @param types The types, in the order to recreate their beans
     * @param reason Why, for the log
     * @return What {@link #recreate(List, String)} answers
     */
    private ReloadingConfigurationWatcher.Outcome recreateTypes(List<Class<?>> types, String reason) {
        List<Held> beans = new ArrayList<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        types.forEach(type -> addActive(beans, seen, type));
        return recreate(beans, reason);
    }

    /**
     * Recreates beans the context holds.
     *
     * @param beans The beans, in the order to recreate them
     * @param reason Why, for the log
     * @return {@link ReloadingConfigurationWatcher.Outcome#IGNORED} when there are none,
     * {@link ReloadingConfigurationWatcher.Outcome#APPLIED} when they were recreated, and
     * {@link ReloadingConfigurationWatcher.Outcome#REQUIRES_RESTART} when one was held but kept, as by a context
     * that does not track bean dependencies
     */
    private ReloadingConfigurationWatcher.Outcome recreate(List<Held> beans, String reason) {
        if (beans.isEmpty() || !(beanContext instanceof WatchableBeanContext context)) {
            return ReloadingConfigurationWatcher.Outcome.IGNORED;
        }
        LOG.debug("Recreating {}: {}", beans, reason);
        boolean recreated = false;
        boolean kept = false;
        for (Held held : beans) {
            if (context.recreate(held.bean())) {
                recreated = true;
            } else if (isActive(held)) {
                // a bean the context cannot recreate, such as a singleton registered at runtime, or any bean of a
                // context that does not track bean dependencies: it is kept, and built again after a restart. A bean
                // destroyed with one recreated before it is not active any more, and is built again when next asked for
                kept = true;
            }
        }
        return recreated && !kept ? ReloadingConfigurationWatcher.Outcome.APPLIED : ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART;
    }

    private boolean isActive(Held held) {
        return beanContext.getActiveBeanRegistrations(held.type()).stream().anyMatch(registration -> registration.bean() == held.bean());
    }

    private void addActive(List<Held> beans, Set<Object> seen, Class<?> type) {
        for (BeanRegistration<?> registration : beanContext.getActiveBeanRegistrations(type)) {
            add(beans, seen, registration, type);
        }
    }

    private static void add(List<Held> beans, Set<Object> seen, BeanRegistration<?> registration, Class<?> type) {
        Object bean = registration.bean();
        if (seen.add(bean)) {
            beans.add(new Held(bean, type));
        }
    }

    /**
     * A bean the context held, and the type it was found by.
     *
     * @param bean The bean
     * @param type The type
     */
    private record Held(Object bean, Class<?> type) {
    }
}
