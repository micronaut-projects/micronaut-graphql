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
import graphql.ExecutionResult;
import graphql.GraphQL;
import graphql.GraphqlErrorBuilder;
import graphql.ParseAndValidate;
import graphql.parser.ParserOptions;
import graphql.schema.GraphQLSchema;
import io.micronaut.context.BeanProvider;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.graphql.BoundedDocumentMap;
import io.micronaut.graphql.ExecutionSchema;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.ExecutionParserOptions;
import io.micronaut.graphql.GraphQLExecutionConfiguration;
import io.micronaut.graphql.GraphQLInterceptor;
import io.micronaut.graphql.GraphQLRequest;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Resolves the document of a request that names a persisted document: by its identifier, in the
 * {@code documentId} parameter, or by its SHA-256 hash, in the {@code persistedQuery} extension
 * of the <a href="https://github.com/apollographql/apollo-link-persisted-queries#protocol">automatic
 * persisted queries protocol</a>. A request that sends a document with its hash registers it, if
 * it parses and validates against the schema. When only trusted documents may be executed, a
 * request that sends a document is executed only if a store has that same document.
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
    private static final String NOT_SUPPORTED = "PersistedQueryNotSupported";
    private static final String NOT_SUPPORTED_CODE = "PERSISTED_QUERY_NOT_SUPPORTED";
    private static final String SHA256_HASH = "sha256Hash";
    private static final int MAX_DESCRIBED_ID = 64;
    private static final Logger LOG = LoggerFactory.getLogger(PersistedDocumentInterceptor.class);

    private final List<PersistedDocumentStore> stores;
    private final BeanProvider<GraphQL> graphQL;
    private final boolean trustedOnly;
    private final int maxDocumentLength;
    private final ParserOptions parserOptions;
    private final @Nullable BoundedDocumentMap<String, String> registered;

    PersistedDocumentInterceptor(List<PersistedDocumentStore> stores,
                                 BeanProvider<GraphQL> graphQL,
                                 PersistedDocumentsConfiguration configuration,
                                 GraphQLExecutionConfiguration executionConfiguration) {
        configuration.requireEnabledIfTrustedOnly();
        // the options that the executor parses the document with
        this.parserOptions = ExecutionParserOptions.of(executionConfiguration);
        List<PersistedDocumentStore> sorted = new ArrayList<>(stores);
        OrderUtil.sort(sorted);
        this.stores = List.copyOf(sorted);
        this.graphQL = graphQL;
        this.trustedOnly = configuration.isTrustedOnly();
        PersistedDocumentsConfiguration.AutomaticConfiguration automatic = configuration.getAutomatic();
        this.maxDocumentLength = (int) Math.min(automatic.getMaxDocumentLength(), automatic.getMaxWeight());
        int maxSize = automatic.getMaxSize();
        this.registered = trustedOnly || !automatic.isEnabled() || maxSize <= 0
                ? null
                : new BoundedDocumentMap<>(maxSize, automatic.getMaxWeight(), (hash, document) -> document.length());
    }

    @Override
    public int getOrder() {
        // later interceptors see the document
        return HIGHEST_PRECEDENCE;
    }

    @Override
    public CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
        String documentId = request.getDocumentId();
        Object persistedQuery = request.getExtensions().get(PERSISTED_QUERY);
        if (documentId != null && persistedQuery != null) {
            return error(GraphQLErrorType.BAD_REQUEST, "A request cannot have both a documentId and a persistedQuery extension", null);
        }
        if (documentId != null) {
            return byIdentifier(documentId, request, chain);
        }
        if (persistedQuery != null) {
            return byHash(persistedQuery, request, chain);
        }
        if (trustedOnly) {
            if (request.getDocument().isEmpty()) {
                return error(GraphQLErrorType.PERSISTED_DOCUMENT_REQUIRED, "Only persisted documents may be executed", null);
            }
            return ifTrusted(DocumentIds.sha256(request.getDocument()), request, chain);
        }
        return chain.proceed(request);
    }

    private CompletionStage<ExecutionResult> byIdentifier(String documentId, GraphQLRequest request, Chain chain) {
        if (!request.getDocument().isEmpty()) {
            return error(GraphQLErrorType.BAD_REQUEST, "A request cannot have both a document and a documentId", null);
        }
        return then(trusted(DocumentIds.canonical(documentId)), found -> found == null
                ? error(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_FOUND, "No persisted document has the identifier " + describe(documentId), null)
                : chain.proceed(request.mutate().document(found).build()));
    }

    private CompletionStage<ExecutionResult> byHash(Object persistedQuery, GraphQLRequest request, Chain chain) {
        String hash = hash(persistedQuery);
        if (hash == null) {
            return error(GraphQLErrorType.BAD_REQUEST, "The persistedQuery extension must have version 1 and a SHA-256 sha256Hash", null);
        }
        String document = request.getDocument();
        if (document.isEmpty()) {
            return then(trusted(hash), found -> proceedWith(found != null ? found : registered(hash), request, chain));
        }
        if (!trustedOnly && registered != null && !registered.containsKey(hash) && document.length() > maxDocumentLength) {
            // reject oversized untrusted documents before hashing them
            return then(trusted(hash), found -> document.equals(found)
                    ? chain.proceed(request)
                    : error(GraphQLErrorType.BAD_REQUEST,
                            "The persistedQuery document exceeds the maximum length of " + maxDocumentLength, null));
        }
        String mismatch = DocumentIds.mismatch(hash, document);
        if (mismatch != null) {
            return error(GraphQLErrorType.BAD_REQUEST, "The persistedQuery sha256Hash does not match the document. " + mismatch, null);
        }
        return trustedOnly ? ifTrusted(hash, request, chain) : proceedAndRegister(hash, document, request, chain);
    }

    /**
     * Executes the document that the hash of a request names, if there is one.
     */
    private CompletionStage<ExecutionResult> proceedWith(@Nullable String document, GraphQLRequest request, Chain chain) {
        if (document != null) {
            return chain.proceed(request.mutate().document(document).build());
        }
        // a client that is told the document is not found sends it to register it, which
        // it would do for every request if registration were off: it stops sending hashes
        return registered == null
                ? error(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_SUPPORTED, NOT_SUPPORTED, NOT_SUPPORTED_CODE)
                : error(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_FOUND, NOT_FOUND, NOT_FOUND_CODE);
    }

    private CompletionStage<ExecutionResult> proceedAndRegister(String hash, String document, GraphQLRequest request, Chain chain) {
        BoundedDocumentMap<String, String> documents = registered;
        if (documents == null || documents.containsKey(hash)) {
            return chain.proceed(request);
        }
        if (document.length() > maxDocumentLength) {
            // a limit on what is registered: a trusted document, or one already registered, is not a candidate
            return then(trusted(hash), found -> document.equals(found)
                    ? chain.proceed(request)
                    : error(GraphQLErrorType.BAD_REQUEST,
                            "The persistedQuery document exceeds the maximum length of " + maxDocumentLength, null));
        }
        // the document is validated against the schema it executed against, which an
        // instrumentation may select for the request, rather than that of the bean
        // recorded for a copy of the request, so that each execution has its own recorder, and a
        // request that is retried does not keep those of its earlier executions
        GraphQLRequest executing = request.mutate().build();
        ExecutionSchema executed = ExecutionSchema.of(executing);
        CompletionStage<ExecutionResult> stage = chain.proceed(executing);
        // the check of the document runs the scalars of the application, and may take the GraphQL
        // bean of the request, on whatever thread gives the result
        PropagatedContext propagated = PropagatedContext.getOrEmpty();
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        stage.whenComplete((executionResult, error) -> {
            if (error == null) {
                try {
                    propagated.propagate(() -> registerIfValid(documents, hash, document, executionResult, executed));
                } catch (Throwable e) {
                    // of restoring the context
                    notChecked(hash, e);
                }
            }
            complete(result, executionResult, error);
        });
        onCancel(result, () -> cancelQuietly(stage));
        return result;
    }

    /**
     * Registers the document that a request sent with its hash, if it was executed and is valid.
     */
    private void registerIfValid(BoundedDocumentMap<String, String> documents, String hash, String document,
                                 @Nullable ExecutionResult result, ExecutionSchema executed) {
        try {
            if (result != null
                    && (result.isDataPresent() || result.getErrors().isEmpty())
                    && isValidDocument(document, executed.get())) {
                documents.put(hash, document);
            }
        } catch (Throwable e) {
            notChecked(hash, e);
        }
    }

    /**
     * The request was executed, and is answered: a document that cannot be checked is not registered.
     */
    private static void notChecked(String hash, Throwable e) {
        LOG.warn("The persisted query {} could not be checked, and is not registered: {}", hash, e.getMessage(), e);
    }

    /**
     * Executes the document of a request only if a store has the same document by its hash.
     */
    private CompletionStage<ExecutionResult> ifTrusted(String hash, GraphQLRequest request, Chain chain) {
        return then(trusted(hash), found -> request.getDocument().equals(found)
                ? chain.proceed(request)
                : error(GraphQLErrorType.PERSISTED_DOCUMENT_REQUIRED, "Only persisted documents may be executed", null));
    }

    private @Nullable String registered(String hash) {
        return registered == null ? null : registered.get(hash);
    }

    /**
     * @return a stage of the document that the first store that has it gives, or of {@code null}
     */
    private CompletionStage<@Nullable String> trusted(String id) {
        CompletableFuture<@Nullable String> result = new CompletableFuture<>();
        AtomicReference<@Nullable CompletionStage<@Nullable String>> active = new AtomicReference<>();
        // a store asked after another one's lookup completed runs on the completion thread
        find(id, 0, result, active, PropagatedContext.getOrEmpty());
        onCancel(result, () -> {
            // the lookup of the store that is being asked
            CompletionStage<@Nullable String> lookup = active.get();
            if (lookup != null) {
                cancelQuietly(lookup);
            }
        });
        return result;
    }

    private void find(String id, int index, CompletableFuture<@Nullable String> result,
                      AtomicReference<@Nullable CompletionStage<@Nullable String>> active, PropagatedContext propagated) {
        if (result.isDone()) {
            return;
        }
        if (index == stores.size()) {
            result.complete(null);
            return;
        }
        try {
            CompletionStage<@Nullable String> lookup = propagated.propagate(() -> stores.get(index).find(id));
            active.set(lookup);
            if (result.isCancelled()) {
                cancelQuietly(lookup);
                return;
            }
            lookup.whenComplete((document, e) -> {
                if (e != null) {
                    result.completeExceptionally(e);
                } else if (document != null) {
                    result.complete(document);
                } else {
                    find(id, index + 1, result, active, propagated);
                }
            });
        } catch (Throwable e) {
            result.completeExceptionally(e);
        }
    }

    /**
     * Continues with the document a lookup finds. Cancelling the stage this returns cancels the
     * lookup, or the stage that follows it, such as the execution, as cancelling the stage of an
     * execution does, and as the executor does once {@code graphql.execution.timeout} has passed.
     */
    private CompletionStage<ExecutionResult> then(CompletionStage<@Nullable String> lookup,
                                                  Function<@Nullable String, CompletionStage<ExecutionResult>> next) {
        CompletableFuture<@Nullable String> found = lookup.toCompletableFuture();
        if (found.isDone() && !found.isCompletedExceptionally()) {
            // the stage of the execution itself, as for a request that names no persisted document
            return next.apply(found.join());
        }
        PropagatedContext propagated = PropagatedContext.getOrEmpty();
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        AtomicReference<@Nullable CompletionStage<ExecutionResult>> following = new AtomicReference<>();
        found.whenComplete((document, error) -> {
            try {
                propagated.propagate(() -> {
                    if (error != null) {
                        result.completeExceptionally(error);
                    } else if (!result.isDone()) {
                        follow(next.apply(document), result, following);
                    }
                });
            } catch (Throwable e) {
                result.completeExceptionally(e);
            }
        });
        onCancel(result, () -> {
            found.cancel(false);
            CompletionStage<ExecutionResult> stage = following.get();
            if (stage != null) {
                cancelQuietly(stage);
            }
        });
        return result;
    }

    /**
     * Completes a result as the stage that follows a lookup does.
     */
    private static void follow(CompletionStage<ExecutionResult> stage, CompletableFuture<ExecutionResult> result,
                               AtomicReference<@Nullable CompletionStage<ExecutionResult>> following) {
        following.set(stage);
        stage.whenComplete((executionResult, e) -> complete(result, executionResult, e));
        if (result.isDone()) {
            // cancelled meanwhile
            cancelQuietly(stage);
        }
    }

    private static void cancelQuietly(CompletionStage<?> stage) {
        try {
            stage.toCompletableFuture().cancel(false);
        } catch (UnsupportedOperationException e) {
            // a stage of a store or an interceptor that cannot be converted cannot be cancelled either
        }
    }

    private static <T> void complete(CompletableFuture<T> result, T value, @Nullable Throwable error) {
        if (error != null) {
            result.completeExceptionally(error);
        } else {
            result.complete(value);
        }
    }

    private static void onCancel(CompletableFuture<?> result, Runnable action) {
        result.whenComplete((value, e) -> {
            if (e instanceof CancellationException) {
                action.run();
            }
        });
    }

    private static @Nullable String hash(Object persistedQuery) {
        if (persistedQuery instanceof Map<?, ?> map
                && map.get("version") instanceof Number version && isOne(version)
                && map.get(SHA256_HASH) instanceof String hash) {
            String canonical = DocumentIds.canonical(hash);
            return DocumentIds.isDigest(canonical) ? canonical : null;
        }
        return null;
    }

    private static boolean isOne(Number version) {
        // exactly: neither 1.5 nor 1.00000000000000001 is version 1
        try {
            return new BigDecimal(version.toString()).compareTo(BigDecimal.ONE) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static CompletionStage<ExecutionResult> error(GraphQLErrorType type, String message, @Nullable String code) {
        GraphqlErrorBuilder<?> error = GraphqlErrorBuilder.newError().message(message).errorType(type);
        if (code != null) {
            // the code that clients of automatic persisted queries look for
            error.extensions(Map.of("code", code));
        }
        return CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().addError(error.build()).build());
    }

    private boolean isValidDocument(String document, @Nullable GraphQLSchema executed) {
        ExecutionInput input = ExecutionInput.newExecutionInput(document)
                .graphQLContext(Map.of(ParserOptions.class, parserOptions))
                .build();
        GraphQLSchema schema = executed != null ? executed : graphQL.get().getGraphQLSchema();
        return !ParseAndValidate.parseAndValidate(schema, input).isFailure();
    }

    private static String describe(String id) {
        return id.length() > MAX_DESCRIBED_ID ? id.substring(0, MAX_DESCRIBED_ID) + "..." : id;
    }
}
