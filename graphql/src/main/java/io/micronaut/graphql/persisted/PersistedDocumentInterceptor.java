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
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap;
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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
    private final @Nullable Map<String, String> registered;
    private final @Nullable Duration timeout;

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
        this.timeout = executionConfiguration.getTimeout();
        PersistedDocumentsConfiguration.AutomaticConfiguration automatic = configuration.getAutomatic();
        this.maxDocumentLength = automatic.getMaxDocumentLength();
        int maxSize = automatic.getMaxSize();
        this.registered = trustedOnly || !automatic.isEnabled() || maxSize <= 0
                ? null
                : new ConcurrentLinkedHashMap.Builder<String, String>()
                        .maximumWeightedCapacity(maxSize)
                        .build();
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
            return then(trusted(DocumentIds.canonical(documentId)), found -> found == null
                    ? error(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_FOUND, "No persisted document has the identifier " + describe(documentId), null)
                    : chain.proceed(request.mutate().document(found).build()));
        }
        if (persistedQuery == null) {
            return trustedOnly ? ifTrusted(DocumentIds.sha256(document), request, chain) : chain.proceed(request);
        }
        String hash = hash(persistedQuery);
        if (hash == null) {
            return error(GraphQLErrorType.BAD_REQUEST, "The persistedQuery extension must have version 1 and a SHA-256 sha256Hash", null);
        }
        if (document.isEmpty()) {
            return then(trusted(hash), found -> {
                String resolved = found != null ? found : registered(hash);
                if (resolved != null) {
                    return chain.proceed(request.mutate().document(resolved).build());
                }
                // a client that is told the document is not found sends it to register it, which
                // it would do for every request if registration were off: it stops sending hashes
                return registered == null
                        ? error(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_SUPPORTED, NOT_SUPPORTED, NOT_SUPPORTED_CODE)
                        : error(GraphQLErrorType.PERSISTED_DOCUMENT_NOT_FOUND, NOT_FOUND, NOT_FOUND_CODE);
            });
        }
        String mismatch = DocumentIds.mismatch(hash, document);
        if (mismatch != null) {
            return error(GraphQLErrorType.BAD_REQUEST, "The persistedQuery sha256Hash does not match the document. " + mismatch, null);
        }
        if (trustedOnly) {
            return ifTrusted(hash, request, chain);
        }
        return proceedAndRegister(hash, document, request, chain);
    }

    private CompletionStage<ExecutionResult> proceedAndRegister(String hash, String document, GraphQLRequest request, Chain chain) {
        if (registered == null || registered.containsKey(hash)) {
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
        CompletableFuture<ExecutionResult> result = new CompletableFuture<>();
        stage.whenComplete((executionResult, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
                return;
            }
            try {
                if (executionResult != null
                        && (executionResult.isDataPresent() || executionResult.getErrors().isEmpty())
                        && isValidDocument(document, executed.get())) {
                    registered.putIfAbsent(hash, document);
                }
            } catch (RuntimeException e) {
                // the request was answered: a document that cannot be checked is not registered
                LOG.warn("The persisted query {} could not be checked, and is not registered: {}", hash, e.getMessage(), e);
            }
            result.complete(executionResult);
        });
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                stage.toCompletableFuture().cancel(false);
            }
        });
        return result;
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
        AtomicReference<@Nullable CompletableFuture<@Nullable String>> active = new AtomicReference<>();
        // a store asked after another one's lookup completed runs on the completion thread
        find(id, 0, result, active, PropagatedContext.getOrEmpty());
        // cancelling the result cancels the lookup of the store that is being asked
        result.whenComplete((document, e) -> {
            CompletableFuture<@Nullable String> lookup = active.get();
            if (e instanceof CancellationException && lookup != null) {
                lookup.cancel(false);
            }
        });
        return result;
    }

    private void find(String id, int index, CompletableFuture<@Nullable String> result,
                      AtomicReference<@Nullable CompletableFuture<@Nullable String>> active, PropagatedContext propagated) {
        if (result.isDone()) {
            return;
        }
        if (index == stores.size()) {
            result.complete(null);
            return;
        }
        CompletableFuture<@Nullable String> lookup;
        try {
            lookup = propagated.propagate(() -> stores.get(index).find(id).toCompletableFuture());
        } catch (RuntimeException e) {
            result.completeExceptionally(e);
            return;
        }
        active.set(lookup);
        if (result.isCancelled()) {
            lookup.cancel(false);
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
    }

    /**
     * Continues with the document a lookup finds. Cancelling the stage this returns cancels the
     * lookup, or the stage that follows it, such as the execution, as cancelling the stage of an
     * execution does. A lookup that has not completed within {@code graphql.execution.timeout} is
     * cancelled, and answered as an execution that runs longer is.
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
        found.whenComplete((document, error) -> propagated.propagate(() -> {
            if (error != null) {
                result.completeExceptionally(error);
                return;
            }
            if (result.isDone()) {
                return;
            }
            CompletionStage<ExecutionResult> stage;
            try {
                stage = next.apply(document);
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
                return;
            }
            following.set(stage);
            stage.whenComplete((executionResult, e) -> {
                if (e != null) {
                    result.completeExceptionally(e);
                } else {
                    result.complete(executionResult);
                }
            });
            if (result.isDone()) {
                // cancelled, or the lookup timed out, meanwhile
                stage.toCompletableFuture().cancel(false);
            }
        }));
        result.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                found.cancel(false);
                CompletionStage<ExecutionResult> stage = following.get();
                if (stage != null) {
                    stage.toCompletableFuture().cancel(false);
                }
            }
        });
        if (timeout != null) {
            // the execution has a deadline of its own, which starts once the lookup has completed
            ExecutionResult timedOut = ExecutionResult.newExecutionResult()
                    .addError(GraphqlErrorBuilder.newError()
                            .message("The operation did not complete within " + timeout)
                            .errorType(GraphQLErrorType.TIMEOUT)
                            .build())
                    .build();
            found.copy().orTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS).whenComplete((document, e) -> {
                if (e instanceof TimeoutException && result.complete(timedOut)) {
                    // cancels the lookup of the store that is being asked
                    found.cancel(false);
                    CompletionStage<ExecutionResult> stage = following.get();
                    if (stage != null) {
                        stage.toCompletableFuture().cancel(false);
                    }
                }
            });
        }
        return result;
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
