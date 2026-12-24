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
package io.micronaut.graphql;

import graphql.ExecutionInput;
import io.micronaut.aop.InterceptedProxy;
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.BeanRegistration;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.inject.BeanDefinition;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.instrumentation.DataLoaderInstrumentation;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Resolves and populates the {@link DataLoaderRegistry} for an operation.
 *
 * @since 6.0.0
 */
@Internal
final class OperationDataLoaderSupport {

    private static final Logger LOG = LoggerFactory.getLogger(OperationDataLoaderSupport.class);
    private static final Runnable NOTHING = () -> { };
    private static final Object CALLER_PROVIDER = new Object();

    private final BeanContext beanContext;
    private final @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry;
    private final List<DataLoaderRegistrar> dataLoaderRegistrars;
    private volatile @Nullable List<DataLoaderInstrumentation> dataLoaderInstrumentations;
    /**
     * The bean definition of the registry provider, or {@link #CALLER_PROVIDER} for a provider that has none.
     */
    private volatile @Nullable Object dataLoaderRegistryDefinition;

    OperationDataLoaderSupport(BeanContext beanContext,
                               @Nullable BeanProvider<DataLoaderRegistry> dataLoaderRegistry,
                               List<DataLoaderRegistrar> dataLoaderRegistrars) {
        this.beanContext = beanContext;
        this.dataLoaderRegistry = dataLoaderRegistry;
        this.dataLoaderRegistrars = List.copyOf(dataLoaderRegistrars);
    }

    /**
     * Resolves the registry bean for an operation and a release callback that destroys
     * operation-scoped beans when execution completes.
     *
     * @return the operation registry holder and release hook
     */
    OperationRegistry operationRegistry() {
        BeanProvider<DataLoaderRegistry> provider = dataLoaderRegistry;
        if (provider == null) {
            return OperationRegistry.NONE;
        }
        Object definition = dataLoaderRegistryDefinition;
        if (definition == null) {
            try {
                definition = provider.getDefinition();
            } catch (UnsupportedOperationException e) {
                // a provider of the caller's own, such as a lambda
                definition = CALLER_PROVIDER;
            }
            dataLoaderRegistryDefinition = definition;
        }
        if (!(definition instanceof BeanDefinition<?> beanDefinition) || beanDefinition.isSingleton()) {
            return new OperationRegistry(provider.get(), NOTHING);
        }
        @SuppressWarnings("unchecked")
        BeanRegistration<DataLoaderRegistry> registration = beanContext.getBeanRegistration((BeanDefinition<DataLoaderRegistry>) beanDefinition);
        if (!registration.hasOwnLifecycle()) {
            return new OperationRegistry(registration.bean(), NOTHING);
        }
        // the thread that ends the operation, such as one that times it out, may run outside the request
        PropagatedContext context = PropagatedContext.getOrEmpty();
        AtomicBoolean released = new AtomicBoolean();
        return new OperationRegistry(registration.bean(), () -> {
            if (released.compareAndSet(false, true)) {
                try {
                    context.propagate(() -> {
                        beanContext.destroyBean(registration);
                    });
                } catch (RuntimeException e) {
                    LOG.warn("The data loader registry of an operation could not be destroyed", e);
                }
            }
        });
    }

    void configure(ExecutionInput.Builder builder, GraphQLRequest request) {
        configure(builder, request, dataLoaderRegistry == null ? null : dataLoaderRegistry.get());
    }

    void configure(ExecutionInput.Builder builder, GraphQLRequest request, @Nullable DataLoaderRegistry beanRegistry) {
        DataLoaderRegistry registry = dataLoaderRegistry(builder, request, beanRegistry == null ? null : target(beanRegistry));
        if (registry != null) {
            builder.dataLoaderRegistry(registry);
        }
    }

    /**
     * The request's data loader registry: the application's registry bean, with the loaders of
     * the registrars added to a registry of their own, so that a registry bean that is not
     * request scoped is never changed.
     */
    private @Nullable DataLoaderRegistry dataLoaderRegistry(ExecutionInput.Builder builder, GraphQLRequest request,
                                                            @Nullable DataLoaderRegistry registry) {
        if (dataLoaderRegistrars.isEmpty()) {
            // Avoid allocating a registry when no loaders or registrars exist, and preserve any
            // user-supplied registry bean (e.g. ScheduledDataLoaderRegistry) as configured.
            return registry;
        }
        DataLoaderInstrumentation instrumentation = dataLoaderInstrumentation();
        DataLoaderRegistry registered = instrumentation == null
                ? new DataLoaderRegistry()
                // The loaders of the request, including those registered on first use, are instrumented.
                : DataLoaderRegistry.newRegistry().instrumentation(instrumentation).build();
        for (DataLoaderRegistrar registrar : dataLoaderRegistrars) {
            registrar.registerDataLoaders(registered, request);
        }
        if (instrumentation != null) {
            // a data loader that a registrar built with the instrumentations already calls each once
            registered.getDataLoadersMap().forEach((name, loader) -> {
                DataLoader<?, ?> once = OperationDataLoaderInstrumentation.withoutInstrumentationOf(loader, instrumentation);
                if (once != loader) {
                    registered.register(name, once);
                }
            });
        }
        RegistrarDataLoaders loaders = new RegistrarDataLoaders(registered.getDataLoaders());
        builder.graphQLContext(context -> context.put(RegistrarDataLoaders.KEY, loaders));
        if (registry != null) {
            // As DataLoaderRegistry.combine does, the loaders of the registry bean win. A registry
            // bean built with the instrumentations, as the guide shows, does not call them twice.
            registry.getDataLoadersMap().forEach((name, loader) -> registered.register(name, instrumentation == null
                    ? loader
                    : OperationDataLoaderInstrumentation.withoutInstrumentationOf(loader, instrumentation)));
        }
        return registered;
    }

    /**
     * @return the data loader instrumentation beans, chained, or {@code null} if there are none
     */
    private @Nullable DataLoaderInstrumentation dataLoaderInstrumentation() {
        List<DataLoaderInstrumentation> instrumentations = dataLoaderInstrumentations;
        if (instrumentations == null) {
            List<DataLoaderInstrumentation> beans = new ArrayList<>(beanContext.getBeansOfType(DataLoaderInstrumentation.class));
            OrderUtil.sort(beans);
            instrumentations = List.copyOf(beans);
            dataLoaderInstrumentations = instrumentations;
        }
        if (instrumentations.isEmpty()) {
            return null;
        }
        return instrumentations.size() == 1 ? instrumentations.get(0) : new OperationDataLoaderInstrumentation(instrumentations);
    }

    /**
     * The registry of the current request, rather than the proxy of a request-scoped bean, which
     * looks for the current request each time it is called: GraphQL Java dispatches the registry on
     * the thread that completed the last value it waited for, which may run outside the request.
     */
    private static DataLoaderRegistry target(DataLoaderRegistry registry) {
        return registry instanceof InterceptedProxy<?> proxy && proxy.interceptedTarget() instanceof DataLoaderRegistry target
                ? target
                : registry;
    }

    /**
     * @param registry the registry bean of an operation, if any
     * @param release  what releases it when the operation ends
     */
    record OperationRegistry(@Nullable DataLoaderRegistry registry, Runnable release) {
        static final OperationRegistry NONE = new OperationRegistry(null, NOTHING);
    }
}
