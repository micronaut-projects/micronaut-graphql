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
import graphql.analysis.MaxQueryComplexityInstrumentation;
import graphql.analysis.MaxQueryDepthInstrumentation;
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
import io.micronaut.graphql.security.GraphQLRolesResolver;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Completes the {@link GraphQL} bean:
 * <ul>
 *     <li>replaces GraphQL Java's reflective default property fetcher with a Micronaut
 *     introspection-aware variant, which checks the access annotations of properties, while
 *     preserving explicit data fetchers;</li>
 *     <li>adds the {@link OperationTypeInstrumentation} that enforces the operation types a
 *     request may execute, and the configured depth and complexity limits;</li>
 *     <li>adds a cache of parsed documents, unless the bean has a document provider of its own or
 *     an instrumentation that changes the document or the variables of a request, which GraphQL
 *     Java calls only when it parses a document.</li>
 * </ul>
 *
 * @since 1.0
 */
@Singleton
final class GraphQLBeanCreatedEventListener implements BeanCreatedEventListener<GraphQL> {

    private final GraphQLExecutionConfiguration configuration;
    private final @Nullable GraphQLRolesResolver rolesResolver;

    GraphQLBeanCreatedEventListener(GraphQLExecutionConfiguration configuration, @Nullable GraphQLRolesResolver rolesResolver) {
        this.configuration = configuration;
        this.rolesResolver = rolesResolver;
    }

    @Override
    public GraphQL onCreated(BeanCreatedEvent<GraphQL> event) {
        GraphQL graphQL = event.getBean();
        GraphQLSchema graphQLSchema = graphQL.getGraphQLSchema();
        Instrumentation instrumentation = instrumentation(graphQL.getInstrumentation());
        GraphQLExecutionConfiguration.DocumentCacheConfiguration documentCache = configuration.getDocumentCache();
        // GraphQL Java instruments the document and the variables of a request only when it parses
        // the document, so a cached document would skip an instrumentation that changes either
        boolean cacheDocuments = documentCache.isEnabled()
                && graphQL.getPreparsedDocumentProvider() == NoOpPreparsedDocumentProvider.INSTANCE
                && !instrumentsDocumentAndVariables(instrumentation);
        GraphQLSchema schema = usesSingletonPropertyDataFetcher(graphQLSchema.getCodeRegistry())
                ? graphQLSchema.transform(builder -> builder.codeRegistry(graphQLSchema.getCodeRegistry().transform(codeRegistry ->
                        codeRegistry.defaultDataFetcher(MicronautBeanPropertyDataFetcher.factory(rolesResolver)))))
                : graphQLSchema;
        return graphQL.transform(builder -> {
            builder.instrumentation(instrumentation);
            if (schema != graphQLSchema) {
                builder.schema(schema);
            }
            if (cacheDocuments) {
                builder.preparsedDocumentProvider(new CachingPreparsedDocumentProvider(
                        documentCache.getMaximumSize(),
                        documentCache.getMaximumDocumentLength()));
            }
        });
    }

    private Instrumentation instrumentation(Instrumentation existing) {
        Instrumentation instrumentation = OperationTypeInstrumentation.apply(existing);
        GraphQLExecutionConfiguration.LimitsConfiguration limits = configuration.getLimits();
        if (limits.getMaxDepth() == null && limits.getMaxComplexity() == null) {
            return instrumentation;
        }
        List<Instrumentation> instrumentations = new ArrayList<>(4);
        if (instrumentation instanceof ChainedInstrumentation chained) {
            instrumentations.addAll(chained.getInstrumentations());
        } else if (instrumentation != SimplePerformantInstrumentation.INSTANCE) {
            instrumentations.add(instrumentation);
        }
        if (limits.getMaxDepth() != null) {
            instrumentations.add(new MaxQueryDepthInstrumentation(limits.getMaxDepth()));
        }
        if (limits.getMaxComplexity() != null) {
            instrumentations.add(new MaxQueryComplexityInstrumentation(limits.getMaxComplexity()));
        }
        return new ChainedInstrumentation(instrumentations);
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
        Class<?> declaring;
        try {
            declaring = instrumentation.getClass().getMethod("instrumentDocumentAndVariables",
                    DocumentAndVariables.class, InstrumentationExecutionParameters.class, InstrumentationState.class).getDeclaringClass();
        } catch (NoSuchMethodException e) {
            return true;
        }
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

    private boolean usesSingletonPropertyDataFetcher(GraphQLCodeRegistry codeRegistry) {
        return GraphQLCodeRegistry.newCodeRegistry(codeRegistry).getDefaultDataFetcherFactory()
                == SingletonPropertyDataFetcher.singletonFactory();
    }
}
