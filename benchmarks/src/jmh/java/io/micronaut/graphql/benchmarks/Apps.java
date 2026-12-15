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
package io.micronaut.graphql.benchmarks;

import graphql.ExecutionResult;
import graphql.GraphQL;
import io.micronaut.context.ApplicationContext;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Starts the application contexts of the benchmarks, and checks results.
 */
final class Apps {

    /**
     * The annotated API, schema first.
     */
    static final String SCHEMA_FIRST = "schema-first";

    /**
     * The id of the schema-first module, which names the classes the processor generates for it.
     */
    static final String SCHEMA_FIRST_MODULE = "schemafirst";

    /**
     * The id of the code-first module.
     */
    static final String CODE_FIRST_MODULE = "codefirst";

    /**
     * The annotated API, code first.
     */
    static final String CODE_FIRST = "code-first";

    /**
     * The schema-first SDL, wired by hand with DataFetchers.
     */
    static final String HAND_WRITTEN = "hand-written";

    private Apps() {
    }

    /**
     * @param api   the API: {@link #SCHEMA_FIRST}, {@link #CODE_FIRST} or {@link #HAND_WRITTEN}
     * @param extra more configuration, which wins
     * @return the configuration of a context with that API. Resolver methods run on the calling
     * thread unless {@code extra} says otherwise, so that the in-process benchmarks measure
     * GraphQL rather than a thread hop.
     */
    static Map<String, Object> configuration(String api, Map<String, Object> extra) {
        Map<String, Object> configuration = new HashMap<>();
        configuration.put("benchmark.api", api);
        configuration.put("graphql.schema.offload-blocking", false);
        configuration.putAll(extra);
        return configuration;
    }

    /**
     * @param api   the API
     * @param extra more configuration
     * @return a started context with that API, which builds the schema of the API's module from the
     * class that the processor generated for it, without parsing SDL: the class of the other
     * module is hidden
     */
    static ApplicationContext start(String api, Map<String, Object> extra) {
        List<String> hidden = switch (api) {
            case SCHEMA_FIRST -> List.of(CODE_FIRST_MODULE);
            case CODE_FIRST -> List.of(SCHEMA_FIRST_MODULE);
            case HAND_WRITTEN -> List.of(SCHEMA_FIRST_MODULE, CODE_FIRST_MODULE);
            default -> throw new IllegalArgumentException("Unknown API " + api);
        };
        return ApplicationContext.builder()
                .classLoader(new ApiClassLoader(Apps.class.getClassLoader(), hidden))
                .properties(configuration(api, extra))
                .start();
    }

    /**
     * @param executor the executor
     * @param document the document
     * @return the result, which has no errors
     */
    static ExecutionResult execute(GraphQLExecutor executor, String document) {
        return ok(executor.execute(GraphQLRequest.builder(document).build()).toCompletableFuture().join());
    }

    /**
     * @param graphQL  the GraphQL instance
     * @param document the document
     * @return the result, which has no errors
     */
    static ExecutionResult execute(GraphQL graphQL, String document) {
        return ok(graphQL.executeAsync(builder -> builder.query(document)).join());
    }

    /**
     * @param result a result
     * @return the result, if it has no errors
     */
    static ExecutionResult ok(ExecutionResult result) {
        if (!result.getErrors().isEmpty()) {
            throw new IllegalStateException("The query failed: " + result.getErrors());
        }
        return result;
    }

    /**
     * Checks a result's data.
     *
     * @param what     what was executed, for the message
     * @param result   the result
     * @param expected the expected data
     */
    static void check(String what, ExecutionResult result, Object expected) {
        Object data = result.getData();
        if (!Objects.equals(data, expected)) {
            throw new IllegalStateException(what + " returned " + data + ", expected " + expected);
        }
    }

    /**
     * Checks that a context of an annotated API built its schema from the class that the processor
     * generated for its module: a definition that the parser builds knows where it is in its file.
     *
     * @param api     the API
     * @param graphQL the GraphQL instance of the context
     */
    static void checkGenerated(String api, GraphQL graphQL) {
        if (!api.equals(HAND_WRITTEN) && graphQL.getGraphQLSchema().getQueryType().getDefinition().getSourceLocation() != null) {
            throw new IllegalStateException("The " + api + " context parsed its SDL, rather than building it from the generated class");
        }
    }

    /**
     * Checks the document cache of a GraphQL instance.
     *
     * @param graphQL the instance
     * @param cached  whether it should cache documents
     */
    static void checkDocumentCache(GraphQL graphQL, boolean cached) {
        String provider = graphQL.getPreparsedDocumentProvider().getClass().getSimpleName();
        if (provider.equals("CachingPreparsedDocumentProvider") != cached) {
            throw new IllegalStateException("The GraphQL bean's document provider is " + provider + ", expected the cache to be "
                    + (cached ? "on" : "off"));
        }
    }
}
