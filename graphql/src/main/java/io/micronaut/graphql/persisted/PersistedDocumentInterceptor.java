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

import graphql.ErrorType;
import graphql.ExecutionResult;
import graphql.GraphQLError;
import graphql.GraphqlErrorBuilder;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.GraphQLInterceptor;
import io.micronaut.graphql.GraphQLRequest;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Resolves the document of a request that names a persisted document: by its identifier, in the
 * {@code documentId} parameter, or by its SHA-256 hash, in the {@code persistedQuery} extension
 * of the <a href="https://github.com/apollographql/apollo-link-persisted-queries#protocol">automatic
 * persisted queries protocol</a>. A request that sends a document with its hash registers it, once
 * it parses and validates. When only trusted documents may be executed, a request that sends a
 * document is executed only if the document is a trusted one.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
@Singleton
final class PersistedDocumentInterceptor implements GraphQLInterceptor {

    /**
     * The extension of the automatic persisted queries protocol.
     */
    static final String PERSISTED_QUERY = "persistedQuery";

    private static final String NOT_FOUND = "PersistedQueryNotFound";
    private static final String NOT_FOUND_CODE = "PERSISTED_QUERY_NOT_FOUND";
    private static final String SHA256_HASH = "sha256Hash";

    private final List<PersistedDocumentStore> stores;
    private final boolean trustedOnly;
    private final @Nullable Map<String, String> registered;

    PersistedDocumentInterceptor(List<PersistedDocumentStore> stores, PersistedDocumentsConfiguration configuration) {
        List<PersistedDocumentStore> sorted = new ArrayList<>(stores);
        OrderUtil.sort(sorted);
        this.stores = List.copyOf(sorted);
        this.trustedOnly = configuration.isTrustedOnly();
        PersistedDocumentsConfiguration.AutomaticConfiguration automatic = configuration.getAutomatic();
        this.registered = trustedOnly || !automatic.isEnabled() ? null : lru(Math.max(automatic.getMaxSize(), 0));
    }

    @Override
    public int getOrder() {
        // later interceptors see the document
        return HIGHEST_PRECEDENCE;
    }

    @Override
    public CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
        String document = request.getDocument();
        String documentId = request.getDocumentId();
        Object persistedQuery = request.getExtensions().get(PERSISTED_QUERY);
        if (documentId != null) {
            if (!document.isEmpty()) {
                return error(GraphQLErrorType.BAD_REQUEST, "A request cannot have both a document and a documentId", null);
            }
            String found = trusted(DocumentIds.canonical(documentId));
            if (found == null) {
                return error(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_FOUND, "No persisted document has the identifier " + documentId, null);
            }
            return chain.proceed(request.mutate().document(found).build());
        }
        if (persistedQuery != null) {
            String hash = hash(persistedQuery);
            if (hash == null) {
                return error(GraphQLErrorType.BAD_REQUEST, "The persistedQuery extension must have version 1 and a SHA-256 sha256Hash", null);
            }
            if (document.isEmpty()) {
                String found = trusted(hash);
                if (found == null && registered != null) {
                    synchronized (registered) {
                        found = registered.get(hash);
                    }
                }
                if (found == null) {
                    return error(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_FOUND, NOT_FOUND, NOT_FOUND_CODE);
                }
                return chain.proceed(request.mutate().document(found).build());
            }
            String mismatch = DocumentIds.mismatch(hash, document);
            if (mismatch != null) {
                return error(GraphQLErrorType.BAD_REQUEST, "The persistedQuery sha256Hash does not match the document. " + mismatch, null);
            }
            if (trustedOnly) {
                return trusted(hash) == null ? notTrusted() : chain.proceed(request);
            }
            if (registered == null) {
                return chain.proceed(request);
            }
            return chain.proceed(request).thenApply(result -> {
                if (parsedAndValidated(result)) {
                    synchronized (registered) {
                        registered.put(hash, document);
                    }
                }
                return result;
            });
        }
        if (trustedOnly && trusted(DocumentIds.sha256(document)) == null) {
            return notTrusted();
        }
        return chain.proceed(request);
    }

    private @Nullable String trusted(String id) {
        for (PersistedDocumentStore store : stores) {
            String document = store.find(id);
            if (document != null) {
                return document;
            }
        }
        return null;
    }

    private static @Nullable String hash(Object persistedQuery) {
        if (persistedQuery instanceof Map<?, ?> map
                && map.get("version") instanceof Number version && version.intValue() == 1
                && map.get(SHA256_HASH) instanceof String hash) {
            String canonical = DocumentIds.canonical(hash);
            return DocumentIds.isDigest(canonical) ? canonical : null;
        }
        return null;
    }

    private static boolean parsedAndValidated(@Nullable ExecutionResult result) {
        if (result == null) {
            return false;
        }
        for (GraphQLError error : result.getErrors()) {
            if (error.getErrorType() == ErrorType.InvalidSyntax || error.getErrorType() == ErrorType.ValidationError) {
                return false;
            }
        }
        return true;
    }

    private static CompletionStage<ExecutionResult> notTrusted() {
        return error(GraphQLErrorType.PERSISTED_DOCUMENT_REQUIRED, "Only persisted documents may be executed", null);
    }

    private static CompletionStage<ExecutionResult> error(GraphQLErrorType type, String message, @Nullable String code) {
        GraphqlErrorBuilder<?> error = GraphqlErrorBuilder.newError().message(message).errorType(type);
        if (code != null) {
            // the code that clients of automatic persisted queries look for
            error.extensions(Map.of("code", code));
        }
        return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().addError(error.build()).build());
    }

    private static Map<String, String> lru(int maxSize) {
        return new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                return size() > maxSize;
            }
        };
    }
}
