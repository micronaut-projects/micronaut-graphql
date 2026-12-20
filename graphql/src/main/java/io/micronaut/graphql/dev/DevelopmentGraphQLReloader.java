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
package io.micronaut.graphql.dev;

import graphql.GraphQL;
import graphql.schema.DataFetcher;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLSchema;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.configuration.graphql.DefaultGraphQLInvocation;
import io.micronaut.configuration.graphql.GraphQLConfiguration;
import io.micronaut.configuration.graphql.GraphQLController;
import io.micronaut.configuration.graphql.GraphiQLController;
import io.micronaut.configuration.graphql.ws.GraphQLWsConfiguration;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Recreates the {@link GraphQL} bean, and what it is built from, in development mode when that changes. It exists only
 * in development mode, so nothing of it is on the path of a request.
 *
 * <ul>
 *     <li>A change of a schema file ({@code .graphqls}, {@code .graphql} or {@code .gqls}) among the resources the
 *     development runtime watches recreates the schema beans and the {@link GraphQL} bean, which read the files when
 *     they are created.</li>
 *     <li>A {@link DataFetcher}, {@link RuntimeWiring}, {@link TypeDefinitionRegistry}, {@link GraphQLSchema} or
 *     {@link GraphQLCodeRegistry} definition registered or removed recreates the schema beans and the {@link GraphQL}
 *     bean, so that the next one is built from the current definitions.</li>
 *     <li>A class change applied in place that retires a classloader recreates the data fetchers too: they would hold,
 *     and run, classes of the retired generation.</li>
 *     <li>A change of the configuration under {@code graphql} recreates the {@link GraphQL} bean, which an application
 *     may build from it. A change of a switch that adds or removes an endpoint, or of the GraphQL over WebSocket path,
 *     asks for a restart instead: only a new context has the route.</li>
 *     <li>A change under {@code graphql.graphiql} recreates the GraphiQL controller, which renders its page once. The
 *     development router builds its whole route table again, at the current paths, when a controller is destroyed, so
 *     the next request is served by the new controller. A change of {@code graphql.path} or
 *     {@code graphql.graphiql.path} recreates the GraphQL and GraphiQL controllers the context holds, for the router to
 *     route at the new paths, and asks for a restart when it holds neither.</li>
 * </ul>
 *
 * <p>The schema beans are the {@link TypeDefinitionRegistry}, {@link RuntimeWiring}, {@link GraphQLSchema} and
 * {@link GraphQLCodeRegistry} singletons the context holds. Each bean is recreated through
 * {@link WatchableBeanContext#recreate(Object)}, which destroys the beans that received it. Nothing is created that was
 * not created already: a bean nobody asked for yet is built from the current state when it is first asked for. The
 * {@link DefaultGraphQLInvocation} looks the {@link GraphQL} bean up for each operation, so the next request, and the
 * next operation of an open GraphQL over WebSocket connection, is executed by the new one; a subscription already
 * running keeps the publisher it was given.</p>
 *
 * <p>A bean held but kept, such as a singleton registered at runtime, needs a restart. The configuration watch asks
 * for one; the resource, definition and class change watches cannot, so they log a warning telling the developer to
 * restart.</p>
 *
 * <p>It holds the context only, never a GraphQL bean: a bean that received one is a dependent of it, which recreating
 * it would destroy along with its watches.</p>
 *
 * <p>It is outside the requirements of the GraphQL package, so it also exists while {@code graphql.enabled} is false or
 * no {@link GraphQL} bean is defined yet, and asks for the restart that enables the endpoints.</p>
 *
 * @author graemerocher
 * @since 5.2.0
 */
@Internal
@Context
@DevelopmentActive
final class DevelopmentGraphQLReloader {

    /**
     * The extensions of GraphQL schema files.
     */
    private static final String[] SCHEMA_FILES = {"**/*.graphqls", "**/*.graphql", "**/*.gqls"};

    /**
     * The resource kinds a schema file may be found under.
     */
    private static final List<ResourceKind> SCHEMA_KINDS = List.of(ResourceKind.CONFIG, ResourceKind.OTHER);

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
     * The properties that decide whether an endpoint exists, and the path of the GraphQL over WebSocket endpoint, which
     * is not a controller: a change adds, moves or removes a route only a new context has.
     */
    private static final String[] ROUTES = {
        GraphQLConfiguration.ENABLED_CONFIG,
        GraphQLConfiguration.GraphiQLConfiguration.ENABLED_CONFIG,
        GraphQLWsConfiguration.ENABLED_CONFIG,
        GraphQLConfiguration.PREFIX + "." + GraphQLWsConfiguration.PATH_CONFIG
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
    private static final List<Class<?>> CONTROLLERS = List.of(GraphQLController.class, GraphiQLController.class);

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

    /**
     * @param beanContext The context, watched when it can be
     */
    DevelopmentGraphQLReloader(BeanContext beanContext) {
        this.beanContext = beanContext;
        if (beanContext instanceof WatchableBeanContext watchable) {
            // the first batch is what the GraphQL bean was, or will be, built from: only what changes after it matters
            watchable.definitions(DataFetcher.class).watch(change -> {
                if (changed(change)) {
                    recreateOrWarn(false, "data fetcher definitions changed");
                }
            });
            for (Class<?> type : SCHEMA_TYPES) {
                watchable.definitions(type).watch(change -> {
                    if (changed(change)) {
                        recreateOrWarn(false, type.getSimpleName() + " definitions changed");
                    }
                });
            }
            for (ResourceKind kind : SCHEMA_KINDS) {
                watchable.resources(kind).include(SCHEMA_FILES).watch(this::onSchemaChange);
            }
            watchable.configuration(GraphQLConfiguration.PREFIX).watchReloading(this::onConfigurationChange);
            watchable.classChanges().watch(this::onClassChange);
        }
    }

    private void onSchemaChange(ResourceChange change) {
        if (!change.initial() && !change.isEmpty()) {
            recreateOrWarn(false, "the schema files " + change.changed() + change.removed() + CHANGED);
        }
    }

    private ReloadingConfigurationWatcher.Outcome onConfigurationChange(ConfigurationChange change) {
        if (change.touchesAny(ROUTES)) {
            // a route the router built from the old value: only a new context has the routes the configuration asks for
            LOG.debug("A GraphQL endpoint was enabled, disabled or moved: a restart applies it");
            return ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART;
        }
        ReloadingConfigurationWatcher.Outcome routes;
        if (change.touchesAny(PATHS)) {
            // the development router builds its whole table again, at the current paths, once a controller is
            // destroyed: the GraphQL controllers the context holds are recreated for that, and the GraphiQL page, which
            // names both paths, is rendered again by the new controller
            routes = recreate(CONTROLLERS, "a GraphQL endpoint moved");
            if (routes == ReloadingConfigurationWatcher.Outcome.IGNORED) {
                // no controller to recreate: the table keeps the routes at the old paths
                LOG.debug("A GraphQL endpoint moved before its controller was created: a restart applies it");
                return ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART;
            }
        } else if (change.touches(GRAPHIQL)) {
            // the controller renders the GraphiQL page once: a new one renders it from the new configuration, and the
            // development router, which builds its table again when a controller is destroyed, routes to the new one
            routes = recreate(List.of(GraphiQLController.class), CONFIGURATION_UNDER + GRAPHIQL + CHANGED);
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
     * @param dataFetchers Whether to recreate the data fetchers too
     * @param reason Why, for the log
     */
    private void recreateOrWarn(boolean dataFetchers, String reason) {
        if (recreate(dataFetchers, reason) == ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART) {
            LOG.warn("Could not recreate a GraphQL bean in place after {}: it keeps serving what it was built from until the application restarts", reason);
        }
    }

    private static boolean changed(BeanDefinitionChange<?> change) {
        return !change.initial() && (!change.added().isEmpty() || !change.removed().isEmpty());
    }

    /**
     * Recreates the schema beans and the {@link GraphQL} beans the context holds, and when asked the data fetchers.
     *
     * @param dataFetchers Whether to recreate the data fetchers too
     * @param reason Why, for the log
     * @return {@link ReloadingConfigurationWatcher.Outcome#IGNORED} when no such bean was held,
     * {@link ReloadingConfigurationWatcher.Outcome#APPLIED} when they were recreated, and
     * {@link ReloadingConfigurationWatcher.Outcome#REQUIRES_RESTART} when they were held but kept, as by a context
     * that does not track bean dependencies
     */
    private ReloadingConfigurationWatcher.Outcome recreate(boolean dataFetchers, String reason) {
        List<Class<?>> types = new ArrayList<>();
        if (dataFetchers) {
            types.add(DataFetcher.class);
        }
        types.addAll(SCHEMA_TYPES);
        types.add(GraphQL.class);
        return recreate(types, reason);
    }

    /**
     * Recreates the beans of the given types the context holds.
     *
     * @param types The types, in the order to recreate their beans
     * @param reason Why, for the log
     * @return {@link ReloadingConfigurationWatcher.Outcome#IGNORED} when no such bean was held,
     * {@link ReloadingConfigurationWatcher.Outcome#APPLIED} when they were recreated, and
     * {@link ReloadingConfigurationWatcher.Outcome#REQUIRES_RESTART} when one was held but kept, as by a context
     * that does not track bean dependencies
     */
    private ReloadingConfigurationWatcher.Outcome recreate(List<Class<?>> types, String reason) {
        if (!(beanContext instanceof WatchableBeanContext context)) {
            return ReloadingConfigurationWatcher.Outcome.IGNORED;
        }
        // taken first: recreating one destroys the beans that received it, as the graph records them
        List<Held> beans = new ArrayList<>();
        for (Class<?> type : types) {
            addActive(beans, type);
        }
        if (beans.isEmpty()) {
            return ReloadingConfigurationWatcher.Outcome.IGNORED;
        }
        LOG.debug("Recreating {}: {}", types, reason);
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

    private void addActive(List<Held> beans, Class<?> type) {
        for (BeanRegistration<?> registration : beanContext.getActiveBeanRegistrations(type)) {
            Object bean = registration.bean();
            if (beans.stream().noneMatch(taken -> taken.bean() == bean)) {
                beans.add(new Held(bean, type));
            }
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
