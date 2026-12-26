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
import graphql.language.OperationDefinition;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import org.jspecify.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * A GraphQL request, whatever transport it arrived on. {@link GraphQLInterceptor}s see it before
 * it is executed, and can replace it with {@link #mutate()} or add to the
 * {@link ExecutionInput} with {@link #configureExecutionInput(Consumer)}.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
public final class GraphQLRequest {

    private static final Set<OperationDefinition.Operation> ALL_OPERATIONS = Set.of(OperationDefinition.Operation.values());
    private static final VarHandle CONFIGURERS;

    static {
        try {
            CONFIGURERS = MethodHandles.lookup().findVarHandle(GraphQLRequest.class, "executionInputConfigurers", List.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final String document;
    private final @Nullable String documentId;
    private final @Nullable String operationName;
    private final Map<String, @Nullable Object> variables;
    private final Map<String, Object> extensions;
    private final Set<OperationDefinition.Operation> allowedOperations;
    private final @Nullable Locale locale;
    private final @Nullable HttpRequest<?> httpRequest;
    private final @Nullable MutableHttpResponse<?> httpResponse;
    private final Transport transport;
    private final boolean incrementalDelivery;
    // created on first use, once: every view and every registration share the list installed first
    @SuppressWarnings("java:S3077") // volatile publishes the reference, and what it refers to is safe to share
    private volatile @Nullable List<Consumer<ExecutionInput.Builder>> executionInputConfigurers;

    private GraphQLRequest(Builder builder) {
        this.document = Objects.requireNonNull(builder.document, "document");
        this.documentId = builder.documentId == null || builder.documentId.isEmpty() ? null : builder.documentId;
        this.operationName = builder.operationName == null || builder.operationName.isEmpty() ? null : builder.operationName;
        this.variables = builder.variables == null ? Collections.emptyMap() : builder.variables;
        this.extensions = builder.extensions == null ? Collections.emptyMap() : builder.extensions;
        this.allowedOperations = Set.copyOf(builder.allowedOperations);
        this.locale = builder.locale;
        this.httpRequest = builder.httpRequest;
        this.httpResponse = builder.httpResponse;
        this.transport = builder.transport;
        this.incrementalDelivery = builder.incrementalDelivery;
        // each request gets its own copy: the requests built from one builder do not share the
        // configurers that are added to one of them
        this.executionInputConfigurers = builder.executionInputConfigurers == null ? null
                : new ArrayList<>(builder.executionInputConfigurers);
    }

    /**
     * Creates a builder for a request with the given document.
     *
     * @param document the GraphQL document
     * @return the builder
     */
    public static Builder builder(String document) {
        return new Builder(document);
    }

    /**
     * @return the GraphQL document, which is empty when the request names a persisted document,
     * until the document is found: interceptors run after it is
     */
    public String getDocument() {
        return document;
    }

    /**
     * @return the identifier of a persisted document the client sent instead of, or with, the
     * document, see {@code graphql.persisted-documents}; {@code null} if it sent none
     * @since 6.0.0
     */
    public @Nullable String getDocumentId() {
        return documentId;
    }

    /**
     * @return the name of the operation to execute, or {@code null} when the document has one operation
     */
    public @Nullable String getOperationName() {
        return operationName;
    }

    /**
     * @return the variables
     */
    public Map<String, @Nullable Object> getVariables() {
        return variables;
    }

    /**
     * @return the protocol extensions sent with the request
     */
    public Map<String, Object> getExtensions() {
        return extensions;
    }

    /**
     * @return the operation types the request may execute; a {@code GET} request may only execute queries
     */
    public Set<OperationDefinition.Operation> getAllowedOperations() {
        return allowedOperations;
    }

    /**
     * @return the locale of the request, if known
     */
    public @Nullable Locale getLocale() {
        return locale;
    }

    /**
     * @return the HTTP request the operation arrived with, or for a WebSocket the upgrade request
     */
    @SuppressWarnings("java:S1452") // the type of the body is not known
    public @Nullable HttpRequest<?> getHttpRequest() {
        return httpRequest;
    }

    /**
     * The HTTP response that will carry the result. Headers and cookies set on it are sent to the
     * client. {@code null} for transports other than HTTP.
     *
     * @return the HTTP response
     */
    @SuppressWarnings("java:S1452") // the type of the body is not known
    public @Nullable MutableHttpResponse<?> getHttpResponse() {
        return httpResponse;
    }

    /**
     * The transport the request arrived on.
     *
     * <p>For a JSON {@code POST} request whose {@code Accept} header accepts
     * {@code text/event-stream} exactly as much as the better of the JSON media types, the
     * response is a stream of server-sent events only if the operation that executes is a
     * subscription. The transport is then {@link Transport#SSE} if the operation that the incoming
     * document and operation name select is a subscription, and {@link Transport#HTTP} otherwise:
     * it is decided before any interceptor runs. An interceptor that changes the operation, for
     * example by rewriting the document or the operation name, can change the format of the
     * response, which the transport does not follow: for such a request the transport tells a
     * later interceptor whether the operation that the request arrived with is a subscription, not
     * how the request will be answered.</p>
     *
     * @return the transport the request arrived on
     */
    public Transport getTransport() {
        return transport;
    }

    /**
     * Whether the caller can deliver the results of an operation incrementally: the initial result,
     * then a payload for each fragment that the operation defers with {@code @defer}. When
     * incremental delivery is enabled, the result of such an operation is a
     * {@link graphql.incremental.IncrementalExecutionResult}, whose
     * {@linkplain graphql.incremental.IncrementalExecutionResult#getIncrementalItemPublisher() publisher}
     * the caller subscribes to. A request that cannot, the default, is refused before execution
     * with an error of type {@link GraphQLErrorType#INCREMENTAL_DELIVERY_NOT_ACCEPTED} if its
     * operation defers a fragment.
     *
     * @return whether the caller can deliver incremental results
     * @since 6.0.0
     * @see GraphQLExecutionConfiguration.IncrementalConfiguration
     */
    public boolean isIncrementalDelivery() {
        return incrementalDelivery;
    }

    /**
     * Adds a step that configures the {@link ExecutionInput} built for this request, for example to
     * put values in its {@link graphql.GraphQLContext}.
     *
     * @param configurer the configurer
     * @return this request
     */
    public GraphQLRequest configureExecutionInput(Consumer<ExecutionInput.Builder> configurer) {
        configurers().add(Objects.requireNonNull(configurer, "configurer"));
        return this;
    }

    /**
     * @return the steps that configure the {@link ExecutionInput}, in the order they were added: a
     * view, which shows the steps added later too
     */
    public List<Consumer<ExecutionInput.Builder>> getExecutionInputConfigurers() {
        // the view must show the steps added after it was obtained
        return Collections.unmodifiableList(configurers());
    }

    /**
     * @return the list of the steps, which the first caller installs, so that callers that race to
     * install it all get the same list
     */
    @SuppressWarnings("unchecked")
    private List<Consumer<ExecutionInput.Builder>> configurers() {
        List<Consumer<ExecutionInput.Builder>> configurers = executionInputConfigurers;
        if (configurers != null) {
            return configurers;
        }
        List<Consumer<ExecutionInput.Builder>> created = new ArrayList<>(2);
        List<Consumer<ExecutionInput.Builder>> installed =
                (List<Consumer<ExecutionInput.Builder>>) CONFIGURERS.compareAndExchange(this, null, created);
        return installed == null ? created : installed;
    }

    /**
     * Applies the steps that configure the {@link ExecutionInput}, without the view of
     * {@link #getExecutionInputConfigurers()}, so that a request without any allocates nothing.
     *
     * @param builder the builder of the execution input
     */
    void applyExecutionInputConfigurers(ExecutionInput.Builder builder) {
        List<Consumer<ExecutionInput.Builder>> configurers = executionInputConfigurers;
        if (configurers != null) {
            for (Consumer<ExecutionInput.Builder> configurer : configurers) {
                configurer.accept(builder);
            }
        }
    }

    /**
     * Creates a builder initialised from this request, to derive a changed copy.
     *
     * @return the builder
     */
    public Builder mutate() {
        Builder builder = new Builder(document)
                .documentId(documentId)
                .operationName(operationName)
                .variables(variables)
                .extensions(extensions)
                .allowedOperations(allowedOperations)
                .locale(locale)
                .httpRequest(httpRequest)
                .httpResponse(httpResponse)
                .transport(transport)
                .incrementalDelivery(incrementalDelivery);
        List<Consumer<ExecutionInput.Builder>> configurers = executionInputConfigurers;
        if (configurers != null && !configurers.isEmpty()) {
            // copied again by each request that the builder builds
            builder.executionInputConfigurers = List.copyOf(configurers);
        }
        return builder;
    }

    /**
     * The transport a request arrived on.
     */
    public enum Transport {
        /**
         * An HTTP request.
         */
        HTTP,
        /**
         * A message on a graphql-ws WebSocket connection.
         */
        WEBSOCKET,
        /**
         * An HTTP request whose response is a stream of server-sent events.
         *
         * @since 6.0.0
         */
        SSE,
        /**
         * Any other source, such as a direct call to {@link GraphQLExecutor}.
         */
        OTHER
    }

    /**
     * Builder of {@link GraphQLRequest}.
     */
    public static final class Builder {

        private String document;
        private @Nullable String documentId;
        private @Nullable String operationName;
        private @Nullable Map<String, @Nullable Object> variables;
        private @Nullable Map<String, Object> extensions;
        private Set<OperationDefinition.Operation> allowedOperations = ALL_OPERATIONS;
        private @Nullable Locale locale;
        private @Nullable HttpRequest<?> httpRequest;
        private @Nullable MutableHttpResponse<?> httpResponse;
        private Transport transport = Transport.OTHER;
        private boolean incrementalDelivery;
        private @Nullable List<Consumer<ExecutionInput.Builder>> executionInputConfigurers;

        private Builder(String document) {
            this.document = document;
        }

        /**
         * @param document the GraphQL document
         * @return this builder
         */
        public Builder document(String document) {
            this.document = document;
            return this;
        }

        /**
         * @param operationName the name of the operation to execute
         * @return this builder
         */
        public Builder operationName(@Nullable String operationName) {
            this.operationName = operationName;
            return this;
        }

        /**
         * @param variables the variables
         * @return this builder
         */
        public Builder variables(@Nullable Map<String, @Nullable Object> variables) {
            this.variables = variables;
            return this;
        }

        /**
         * @param extensions the protocol extensions
         * @return this builder
         */
        public Builder extensions(@Nullable Map<String, Object> extensions) {
            this.extensions = extensions;
            return this;
        }

        /**
         * @param allowedOperations the operation types the request may execute
         * @return this builder
         */
        public Builder allowedOperations(Set<OperationDefinition.Operation> allowedOperations) {
            if (allowedOperations.isEmpty()) {
                throw new IllegalArgumentException("A request must allow at least one operation type");
            }
            this.allowedOperations = allowedOperations;
            return this;
        }

        /**
         * @param locale the locale of the request
         * @return this builder
         */
        public Builder locale(@Nullable Locale locale) {
            this.locale = locale;
            return this;
        }

        /**
         * @param httpRequest the HTTP request the operation arrived with
         * @return this builder
         */
        public Builder httpRequest(@Nullable HttpRequest<?> httpRequest) {
            this.httpRequest = httpRequest;
            return this;
        }

        /**
         * @param httpResponse the HTTP response that will carry the result
         * @return this builder
         */
        public Builder httpResponse(@Nullable MutableHttpResponse<?> httpResponse) {
            this.httpResponse = httpResponse;
            return this;
        }

        /**
         * @param documentId the identifier of a persisted document, such as
         *                   {@code sha256:<hex digest>}, which the document is looked up by
         * @return this builder
         * @since 6.0.0
         */
        public Builder documentId(@Nullable String documentId) {
            this.documentId = documentId;
            return this;
        }

        /**
         * @param transport the transport the request arrived on
         * @return this builder
         */
        public Builder transport(Transport transport) {
            this.transport = Objects.requireNonNull(transport, "transport");
            return this;
        }

        /**
         * @param incrementalDelivery whether the caller can deliver the results of an operation
         *                            incrementally, see {@link GraphQLRequest#isIncrementalDelivery()}
         * @return this builder
         * @since 6.0.0
         */
        public Builder incrementalDelivery(boolean incrementalDelivery) {
            this.incrementalDelivery = incrementalDelivery;
            return this;
        }

        /**
         * @return the request
         */
        public GraphQLRequest build() {
            return new GraphQLRequest(this);
        }
    }
}
