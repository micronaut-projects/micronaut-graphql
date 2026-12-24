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

import graphql.GraphQL;
import graphql.analysis.FieldComplexityCalculator;
import graphql.execution.instrumentation.ChainedInstrumentation;
import graphql.execution.instrumentation.DocumentAndVariables;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.preparsed.NoOpPreparsedDocumentProvider;
import graphql.schema.GraphQLCodeRegistry;
import graphql.schema.GraphQLSchema;
import graphql.schema.SingletonPropertyDataFetcher;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Completes the {@link GraphQL} bean:
 * <ul>
 *     <li>replaces GraphQL Java's reflective default property fetcher with a Micronaut
 *     introspection-aware variant, which checks the access annotations of properties, while
 *     preserving explicit data fetchers and a default data fetcher of the application's own;</li>
 *     <li>adds the {@link OperationTypeInstrumentation} that enforces the operation types a
 *     request may execute, and the configured depth and complexity limits;</li>
 *     <li>adds the {@link FieldTimeoutInstrumentation}, when a field timeout is configured;</li>
 *     <li>adds a cache of parsed documents, unless the bean has a document provider of its own or
 *     an instrumentation that changes the document or the variables of a request, which GraphQL
 *     Java calls only when it parses a document. When documents are limited, a document is cached
 *     only once the limits let a request execute it;</li>
 *     <li>adds the {@link Instrumentation} beans of the application, in order.</li>
 * </ul>
 *
 * @since 1.0
 */
@Singleton
@RequiresGraphQL
final class GraphQLBeanCreatedEventListener implements BeanCreatedEventListener<GraphQL> {

    /**
     * The name of the instrumentation method that may change the document or the variables.
     */
    static final String INSTRUMENT_DOCUMENT_AND_VARIABLES = "instrumentDocumentAndVariables";

    /**
     * The parameter types of the instrumentation method that may change the document or the variables.
     */
    static final Class<?>[] INSTRUMENT_DOCUMENT_AND_VARIABLES_PARAMETERS = {
        DocumentAndVariables.class, InstrumentationExecutionParameters.class, InstrumentationState.class
    };

    private final GraphQLExecutionConfiguration configuration;
    private final List<Instrumentation> instrumentations;
    private final @Nullable GraphQLRolesResolver rolesResolver;
    private final @Nullable FieldComplexityCalculator complexityCalculator;
    private final List<GraphQLProtectionListener> protectionListeners;
    /**
     * Times out fields, apart from the operations of the executor, so that a field of the
     * {@code GraphQL} bean that the application calls itself is timed out too. {@code null} when
     * no field timeout is configured.
     */
    private final @Nullable TimeoutSweeper fieldTimeouts;

    GraphQLBeanCreatedEventListener(GraphQLExecutionConfiguration configuration, List<Instrumentation> instrumentations,
                                    @Nullable GraphQLRolesResolver rolesResolver) {
        this(configuration, instrumentations, rolesResolver, null, List.of());
    }

    @Inject
    GraphQLBeanCreatedEventListener(GraphQLExecutionConfiguration configuration,
                                    List<Instrumentation> instrumentations,
                                    @Nullable GraphQLRolesResolver rolesResolver,
                                    @Nullable FieldComplexityCalculator complexityCalculator,
                                    List<GraphQLProtectionListener> protectionListeners) {
        this.configuration = configuration;
        this.rolesResolver = rolesResolver;
        this.complexityCalculator = complexityCalculator;
        List<Instrumentation> sorted = new ArrayList<>(instrumentations);
        OrderUtil.sort(sorted);
        this.instrumentations = List.copyOf(sorted);
        this.protectionListeners = List.copyOf(protectionListeners);
        this.fieldTimeouts = configuration.getFieldTimeout() == null && configuration.getFieldTimeouts().isEmpty()
                ? null
                : new TimeoutSweeper();
    }

    @PreDestroy
    void close() {
        if (fieldTimeouts != null) {
            fieldTimeouts.close();
        }
    }

    @Override
    public GraphQL onCreated(BeanCreatedEvent<GraphQL> event) {
        GraphQL graphQL = event.getBean();
        GraphQLSchema graphQLSchema = graphQL.getGraphQLSchema();
        GraphQLExecutionConfiguration.LimitsConfiguration limits = configuration.getLimits();
        List<Instrumentation> limiting = new ArrayList<>(3);
        boolean enforcingLimits = (limits.getMaxDepth() != null && !limits.isObserveOnlyDepth())
                || (limits.getMaxComplexity() != null && !limits.isObserveOnlyComplexity());
        if (limits.getMaxDepth() != null || limits.getMaxComplexity() != null || !protectionListeners.isEmpty()) {
            limiting.add(new ExecutionLimitsInstrumentation(limits, complexityCalculator, protectionListeners));
        }
        // the operation type, then the instrumentation beans, such as metrics and tracing; the
        // limits come last
        Instrumentation instrumentation = instrumentation(graphQL.getInstrumentation());
        GraphQLExecutionConfiguration.DocumentCacheConfiguration documentCache = configuration.getDocumentCache();
        // GraphQL Java instruments the document and the variables of a request only when it parses
        // the document, so a cached document would skip an instrumentation that changes either
        boolean cacheDocuments = documentCache.isEnabled()
                && graphQL.getPreparsedDocumentProvider() == NoOpPreparsedDocumentProvider.INSTANCE
                && !instrumentsDocumentAndVariables(instrumentation);
        CachingPreparsedDocumentProvider cache = null;
        if (cacheDocuments) {
            // the limits are checked once the document is taken from the cache: a document is
            // cached only once they let a request execute it
            cache = new CachingPreparsedDocumentProvider(
                    documentCache.getMaximumSize(),
                    documentCache.getMaximumWeight(),
                    documentCache.getMaximumDocumentLength(),
                    enforcingLimits);
            if (enforcingLimits) {
                limiting.add(cache.admission());
            }
            // last, to see the schema that the request executes against, which the document is
            // validated against, and so cached for
            limiting.add(cache.schemas());
        } else {
            // last, to see the schema that the request executes against, for an interceptor such
            // as that of automatic persisted queries, which validates a document against it
            limiting.add(CachingPreparsedDocumentProvider.SCHEMA_RECORDING);
        }
        if (fieldTimeouts != null) {
            limiting.add(new FieldTimeoutInstrumentation(graphQLSchema, fieldTimeouts, configuration.getFieldTimeout(),
                    configuration.getFieldTimeouts()));
        }
        Instrumentation chained = chain(instrumentation, limiting);
        GraphQLSchema schema = usesSingletonPropertyDataFetcher(graphQLSchema.getCodeRegistry())
                ? graphQLSchema.transform(builder -> builder.codeRegistry(graphQLSchema.getCodeRegistry().transform(codeRegistry ->
                        codeRegistry.defaultDataFetcher(MicronautBeanPropertyDataFetcher.factory(rolesResolver)))))
                : graphQLSchema;
        CachingPreparsedDocumentProvider documentProvider = cache;
        return graphQL.transform(builder -> {
            builder.instrumentation(chained);
            if (schema != graphQLSchema) {
                builder.schema(schema);
            }
            if (documentProvider != null) {
                builder.preparsedDocumentProvider(documentProvider);
            }
        });
    }

    private Instrumentation instrumentation(Instrumentation existing) {
        Instrumentation instrumentation = OperationTypeInstrumentation.apply(existing);
        if (this.instrumentations.isEmpty()) {
            return instrumentation;
        }
        // each instrumentation runs once, however many chains have it: a bean that the GraphQL
        // bean was already built with keeps its place, and the beans' other instrumentations,
        // such as metrics and tracing, come first, to see every operation
        Set<Instrumentation> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        // a subclass of the chain is kept whole, and calls its own instrumentations, so they are
        // not added beside it, whichever of them is found first
        if (instrumentation != SimplePerformantInstrumentation.INSTANCE) {
            delegatesOfSubclasses(instrumentation, false, seen);
        }
        for (Instrumentation bean : this.instrumentations) {
            delegatesOfSubclasses(bean, false, seen);
        }
        List<Instrumentation> chain = new ArrayList<>(4);
        if (instrumentation != SimplePerformantInstrumentation.INSTANCE) {
            flatten(instrumentation, seen, chain);
        }
        List<Instrumentation> instrumentations = new ArrayList<>(4 + this.instrumentations.size());
        for (Instrumentation bean : this.instrumentations) {
            flatten(bean, seen, instrumentations);
        }
        instrumentations.addAll(chain);
        return new ChainedInstrumentation(instrumentations);
    }

    /**
     * @return the instrumentation, followed by the others
     */
    private static Instrumentation chain(Instrumentation instrumentation, List<Instrumentation> following) {
        if (following.isEmpty()) {
            return instrumentation;
        }
        List<Instrumentation> instrumentations = new ArrayList<>(following.size() + 2);
        if (instrumentation.getClass() == ChainedInstrumentation.class) {
            // a subclass of the chain is kept whole, and calls its own instrumentations
            instrumentations.addAll(((ChainedInstrumentation) instrumentation).getInstrumentations());
        } else if (instrumentation != SimplePerformantInstrumentation.INSTANCE) {
            instrumentations.add(instrumentation);
        }
        instrumentations.addAll(following);
        return new ChainedInstrumentation(instrumentations);
    }

    /**
     * Adds the instrumentations of a {@link ChainedInstrumentation}, and of the chains in it, in
     * order, or the instrumentation itself, unless it was added already. A subclass of the chain
     * may change what its instrumentations see, so it is added as it is.
     */
    private static void flatten(Instrumentation instrumentation, Set<Instrumentation> seen, List<Instrumentation> flattened) {
        if (instrumentation.getClass() == ChainedInstrumentation.class) {
            for (Instrumentation chained : ((ChainedInstrumentation) instrumentation).getInstrumentations()) {
                flatten(chained, seen, flattened);
            }
        } else if (seen.add(instrumentation)) {
            flattened.add(instrumentation);
        }
    }

    /**
     * Marks as seen the instrumentations that a subclass of {@link ChainedInstrumentation} calls,
     * through any chains in it, but not the subclass itself, which is added once, as it is.
     *
     * @param inSubclass whether the instrumentation is called by a subclass of the chain
     */
    private static void delegatesOfSubclasses(Instrumentation instrumentation, boolean inSubclass, Set<Instrumentation> seen) {
        if (inSubclass) {
            seen.add(instrumentation);
        }
        if (instrumentation instanceof ChainedInstrumentation chained) {
            boolean subclass = inSubclass || chained.getClass() != ChainedInstrumentation.class;
            for (Instrumentation delegate : chained.getInstrumentations()) {
                delegatesOfSubclasses(delegate, subclass, seen);
            }
        }
    }

    /**
     * Whether the instrumentation, or one that it chains, may change the document or the variables
     * of a request, in {@link Instrumentation#instrumentDocumentAndVariables}, which the
     * instrumentations that do nothing there do not override.
     *
     * @param instrumentation the instrumentation
     * @return whether it may change the document or the variables of a request
     */
    static boolean instrumentsDocumentAndVariables(Instrumentation instrumentation) {
        Method method = instrumentDocumentAndVariablesMethod(instrumentation.getClass());
        if (method == null) {
            return true;
        }
        Class<?> declaring = method.getDeclaringClass();
        if (declaring == ChainedInstrumentation.class) {
            for (Instrumentation chained : ((ChainedInstrumentation) instrumentation).getInstrumentations()) {
                if (instrumentsDocumentAndVariables(chained)) {
                    return true;
                }
            }
            return false;
        }
        return declaring != Instrumentation.class && declaring != SimplePerformantInstrumentation.class;
    }

    /**
     * Looks up the {@code instrumentDocumentAndVariables} method of an instrumentation class, which
     * the {@link InstrumentationMetadataFeature} lets a native image look up.
     *
     * @param type an instrumentation class
     * @return the method, or {@code null} if it cannot be looked up
     */
    static @Nullable Method instrumentDocumentAndVariablesMethod(Class<?> type) {
        try {
            return type.getMethod(INSTRUMENT_DOCUMENT_AND_VARIABLES, INSTRUMENT_DOCUMENT_AND_VARIABLES_PARAMETERS);
        } catch (NoSuchMethodException | LinkageError e) {
            return null;
        }
    }

    private boolean usesSingletonPropertyDataFetcher(GraphQLCodeRegistry codeRegistry) {
        return GraphQLCodeRegistry.newCodeRegistry(codeRegistry).getDefaultDataFetcherFactory()
                == SingletonPropertyDataFetcher.singletonFactory();
    }
}
