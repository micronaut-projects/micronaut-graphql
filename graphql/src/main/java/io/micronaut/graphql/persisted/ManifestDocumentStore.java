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
package io.micronaut.graphql.persisted;

import graphql.ExecutionInput;
import graphql.GraphQL;
import graphql.GraphQLError;
import graphql.ParseAndValidate;
import graphql.ParseAndValidateResult;
import graphql.parser.ParserOptions;
import io.micronaut.context.BeanContext;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.graphql.ExecutionParserOptions;
import io.micronaut.graphql.GraphQLExecutionConfiguration;
import io.micronaut.graphql.GraphQLJsonSerializer;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;

/**
 * The documents of the manifests of {@link PersistedDocumentsConfiguration#getManifests()}. A
 * manifest is a JSON object of documents by identifier, as GraphQL Code Generator writes, or an
 * Apollo persisted query manifest. An identifier that is a SHA-256 digest, with or without a
 * {@code sha256:} prefix, must be the digest of its document.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
@Singleton
final class ManifestDocumentStore implements PersistedDocumentStore, ApplicationEventListener<StartupEvent> {

    private static final String APOLLO_FORMAT = "apollo-persisted-query-manifest";

    private final Map<String, String> documents;
    private final PersistedDocumentsConfiguration configuration;
    private final BeanContext beanContext;
    private final ParserOptions parserOptions;

    ManifestDocumentStore(PersistedDocumentsConfiguration configuration,
                          GraphQLExecutionConfiguration executionConfiguration,
                          ResourceResolver resourceResolver,
                          GraphQLJsonSerializer serializer,
                          BeanContext beanContext) {
        // created when the application starts, so that it fails to start rather than ignore trusted-only
        configuration.requireEnabledIfTrustedOnly();
        this.configuration = configuration;
        this.beanContext = beanContext;
        this.parserOptions = ExecutionParserOptions.of(executionConfiguration);
        Map<String, String> read = new LinkedHashMap<>();
        List<String> manifests = configuration.getManifests();
        if (manifests == null) {
            resourceResolver.getResourceAsStream(PersistedDocumentsConfiguration.DEFAULT_MANIFEST)
                    .ifPresent(in -> read(PersistedDocumentsConfiguration.DEFAULT_MANIFEST, in, serializer, read));
        } else {
            for (String manifest : manifests) {
                Optional<InputStream> in = resourceResolver.getResourceAsStream(manifest);
                if (in.isEmpty()) {
                    throw new ConfigurationException("The persisted document manifest " + manifest + " does not exist");
                }
                read(manifest, in.get(), serializer, read);
            }
        }
        this.documents = Collections.unmodifiableMap(read);
    }

    @Override
    public int getOrder() {
        return LOWEST_PRECEDENCE;
    }

    @Override
    public CompletionStage<@Nullable String> find(String id) {
        return CompletableFuture.completedFuture(documents.get(id));
    }

    /**
     * @return the documents, by canonical identifier
     */
    Map<String, String> documents() {
        return documents;
    }

    @Override
    public void onApplicationEvent(StartupEvent event) {
        if (!configuration.isValidate() || documents.isEmpty()) {
            return;
        }
        GraphQL graphQL = beanContext.findBean(GraphQL.class).orElse(null);
        if (graphQL == null) {
            return;
        }
        // the documents are parsed with the limits that a request's document is parsed with
        Map<Object, Object> context = Map.of(ParserOptions.class, parserOptions);
        Map<String, String> invalid = new LinkedHashMap<>();
        documents.forEach((id, document) -> {
            ParseAndValidateResult result = ParseAndValidate.parseAndValidate(graphQL.getGraphQLSchema(),
                    ExecutionInput.newExecutionInput(document).graphQLContext(context).build());
            if (result.isFailure()) {
                invalid.put(id, result.getErrors().stream().map(GraphQLError::getMessage).collect(Collectors.joining("; ")));
            }
        });
        if (!invalid.isEmpty()) {
            throw new ConfigurationException("Persisted documents do not validate against the schema: " + invalid.entrySet().stream()
                    .map(entry -> entry.getKey() + ": " + entry.getValue())
                    .collect(Collectors.joining(", ")));
        }
    }

    private static void read(String manifest, InputStream in, GraphQLJsonSerializer serializer, Map<String, String> documents) {
        Object json;
        try (in) {
            json = serializer.deserialize(in.readAllBytes(), Object.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read the persisted document manifest " + manifest, e);
        } catch (RuntimeException e) {
            throw new ConfigurationException("The persisted document manifest " + manifest + " is not valid JSON: " + e.getMessage(), e);
        }
        if (!(json instanceof Map<?, ?> map)) {
            throw new ConfigurationException("The persisted document manifest " + manifest + " must be a JSON object");
        }
        if (APOLLO_FORMAT.equals(map.get("format"))) {
            if (!(map.get("operations") instanceof List<?> operations)) {
                throw new ConfigurationException("The persisted document manifest " + manifest + " has no operations array");
            }
            for (Object operation : operations) {
                if (!(operation instanceof Map<?, ?> entry)) {
                    throw new ConfigurationException("An operation of the persisted document manifest " + manifest + " is not an object");
                }
                add(manifest, entry.get("id"), entry.get("body"), documents);
            }
        } else {
            map.forEach((id, document) -> add(manifest, id, document, documents));
        }
    }

    private static void add(String manifest, @Nullable Object id, @Nullable Object document, Map<String, String> documents) {
        if (!(id instanceof String name) || name.isEmpty() || !(document instanceof String body)) {
            throw new ConfigurationException("The persisted document manifest " + manifest
                    + " must give each document as a string, by a non-empty identifier: " + id);
        }
        String canonical = DocumentIds.canonical(name);
        String mismatch = DocumentIds.mismatch(canonical, body);
        if (mismatch != null) {
            throw new ConfigurationException("The persisted document " + name + " of the manifest " + manifest + " is not the"
                    + " document its identifier is the digest of. " + mismatch);
        }
        String existing = documents.putIfAbsent(canonical, body);
        if (existing != null && !existing.equals(body)) {
            throw new ConfigurationException("The persisted document manifests give two documents the identifier " + name);
        }
    }
}
