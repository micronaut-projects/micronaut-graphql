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

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.convert.format.MapFormat;
import io.micronaut.core.naming.conventions.StringConvention;
import io.micronaut.core.util.Toggleable;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Configuration of how GraphQL requests are executed, whatever their transport.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@ConfigurationProperties(GraphQLExecutionConfiguration.PREFIX)
@RequiresGraphQL
public class GraphQLExecutionConfiguration {

    /**
     * The prefix of the execution configuration properties.
     */
    public static final String PREFIX = GraphQLConfiguration.PREFIX + ".execution";

    private @Nullable Duration timeout;
    private @Nullable Duration fieldTimeout;
    private Map<String, Duration> fieldTimeouts = Map.of();
    private DocumentCacheConfiguration documentCache = new DocumentCacheConfiguration();
    private LimitsConfiguration limits = new LimitsConfiguration();
    private ErrorsConfiguration errors = new ErrorsConfiguration();
    private IntrospectionConfiguration introspection = new IntrospectionConfiguration();
    private IncrementalConfiguration incremental = new IncrementalConfiguration();

    /**
     * @return how long an operation may run before it is cancelled, or {@code null} for no limit
     */
    public @Nullable Duration getTimeout() {
        return timeout;
    }

    /**
     * Sets how long an operation may run before it is cancelled and answered with an error
     * classified {@code TIMEOUT}. A subscription's timeout covers only the start of the
     * subscription. Timeouts are checked periodically rather than scheduled for each operation:
     * every tenth of the shortest timeout, but never less often than every 50 ms nor more often
     * than every 2 ms. The check bounds when a timeout is detected: up to one check after it
     * passes. The operation is then stopped at once, and its answer delivered separately, on a
     * virtual thread of its own, so that a pool that the operation's resolvers hold, such as the
     * {@code blocking} executor, does not hold it up; if that thread cannot be started, the thread
     * that checks the timeouts delivers it, and a completion callback that runs synchronously on
     * it delays the detection of other timeouts until it returns, so the bound of one check holds
     * only while that thread is free to run. When the
     * application shuts down, the operations that have a timeout and are still running are
     * cancelled and answered with an error classified {@code UNAVAILABLE} instead. Default none.
     *
     * @param timeout the timeout
     */
    public void setTimeout(@Nullable Duration timeout) {
        if (timeout != null && (timeout.isZero() || timeout.isNegative())) {
            throw new IllegalArgumentException("graphql.execution.timeout must be positive");
        }
        this.timeout = timeout;
    }

    /**
     * @return how long a field may stay pending, or {@code null} for no limit
     * @since 6.0.0
     */
    public @Nullable Duration getFieldTimeout() {
        return fieldTimeout;
    }

    /**
     * Sets how long the value of a field may stay pending before the field is answered with an
     * error classified {@code TIMEOUT}, while the rest of the operation goes on. It applies to
     * every field whose data fetcher returns a {@code CompletionStage} and that
     * {@link #getFieldTimeouts()} does not name, so not to a property, nor to a data fetcher that
     * returns its value from the calling thread. It does not apply to the root fields of a
     * mutation, which run in order: the next one would start while the one that timed out may
     * still run. Default none.
     *
     * @param fieldTimeout the timeout
     * @since 6.0.0
     */
    public void setFieldTimeout(@Nullable Duration fieldTimeout) {
        if (fieldTimeout != null && (fieldTimeout.isZero() || fieldTimeout.isNegative())) {
            throw new IllegalArgumentException(PREFIX + ".field-timeout must be positive");
        }
        this.fieldTimeout = fieldTimeout;
    }

    /**
     * @return the timeouts of single fields, by schema coordinate
     * @since 6.0.0
     */
    public Map<String, Duration> getFieldTimeouts() {
        return fieldTimeouts;
    }

    /**
     * Sets the timeouts of single fields, keyed by schema coordinate, {@code Type.field}. The type
     * is an object type, or an interface, which stands for each type that implements it, except the
     * mutation and the subscription type. The application does not start when no schema has such a
     * field. A timeout of zero exempts the field from {@link #getFieldTimeout()}. Default none.
     *
     * @param fieldTimeouts the timeouts
     * @since 6.0.0
     */
    public void setFieldTimeouts(@MapFormat(keyFormat = StringConvention.RAW, transformation = MapFormat.MapTransformation.FLAT)
                                 Map<String, Duration> fieldTimeouts) {
        fieldTimeouts.forEach((coordinate, timeout) -> {
            if (timeout.isNegative()) {
                throw new IllegalArgumentException(PREFIX + ".field-timeouts." + coordinate + " must not be negative");
            }
        });
        this.fieldTimeouts = Map.copyOf(fieldTimeouts);
    }

    /**
     * @return the configuration of the parsed document cache
     */
    public DocumentCacheConfiguration getDocumentCache() {
        return documentCache;
    }

    /**
     * @param documentCache the configuration of the parsed document cache
     */
    public void setDocumentCache(DocumentCacheConfiguration documentCache) {
        this.documentCache = documentCache;
    }

    /**
     * @return the limits on documents
     */
    public LimitsConfiguration getLimits() {
        return limits;
    }

    /**
     * @param limits the limits on documents
     */
    public void setLimits(LimitsConfiguration limits) {
        this.limits = limits;
    }

    /**
     * @return the configuration of how errors are reported
     */
    public ErrorsConfiguration getErrors() {
        return errors;
    }

    /**
     * @param errors the configuration of how errors are reported
     */
    public void setErrors(ErrorsConfiguration errors) {
        this.errors = errors;
    }

    /**
     * @return who may introspect the schema
     * @since 6.0.0
     */
    public IntrospectionConfiguration getIntrospection() {
        return introspection;
    }

    /**
     * @param introspection who may introspect the schema
     * @since 6.0.0
     */
    public void setIntrospection(IntrospectionConfiguration introspection) {
        this.introspection = introspection;
    }

    /**
     * @return the configuration of incremental delivery, {@code @defer}
     * @since 6.0.0
     */
    public IncrementalConfiguration getIncremental() {
        return incremental;
    }

    /**
     * @param incremental the configuration of incremental delivery, {@code @defer}
     * @since 6.0.0
     */
    public void setIncremental(IncrementalConfiguration incremental) {
        this.incremental = incremental;
    }

    /**
     * Configuration of the cache of parsed and validated documents. It is used only when the
     * {@link graphql.GraphQL} bean has no {@link graphql.execution.preparsed.PreparsedDocumentProvider}
     * of its own.
     */
    @ConfigurationProperties(DocumentCacheConfiguration.PREFIX)
    @RequiresGraphQL
    public static class DocumentCacheConfiguration implements Toggleable {

        /**
         * The prefix of the document cache configuration properties.
         */
        public static final String PREFIX = "document-cache";

        /**
         * The default maximum number of cached documents.
         */
        public static final int DEFAULT_MAXIMUM_SIZE = 1000;

        /**
         * The default maximum total length, in characters, of the cached documents.
         */
        public static final long DEFAULT_MAXIMUM_WEIGHT = 1_048_576;

        /**
         * The default maximum length, in characters, of a document that may be cached.
         */
        public static final int DEFAULT_MAXIMUM_DOCUMENT_LENGTH = 65_536;

        private boolean enabled = true;
        private int maximumSize = DEFAULT_MAXIMUM_SIZE;
        private long maximumWeight = DEFAULT_MAXIMUM_WEIGHT;
        private int maximumDocumentLength = DEFAULT_MAXIMUM_DOCUMENT_LENGTH;

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether parsed and validated documents are cached. Default true.
         *
         * @param enabled whether documents are cached
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * @return the maximum number of cached documents
         */
        public int getMaximumSize() {
            return maximumSize;
        }

        /**
         * Sets the maximum number of cached documents; the least recently used are evicted first.
         * Default 1000.
         *
         * @param maximumSize the maximum number of cached documents
         */
        public void setMaximumSize(int maximumSize) {
            if (maximumSize < 1) {
                throw new IllegalArgumentException("graphql.execution.document-cache.maximum-size must be at least 1");
            }
            this.maximumSize = maximumSize;
        }

        /**
         * @return the maximum total length, in characters, of the cached documents
         * @since 6.0.0
         */
        public long getMaximumWeight() {
            return maximumWeight;
        }

        /**
         * Sets the maximum total length, in characters, of the cached documents; the least
         * recently used are evicted first. The cache never holds more than the
         * {@code maximum-size} documents either. Default {@value #DEFAULT_MAXIMUM_WEIGHT}.
         *
         * @param maximumWeight the maximum total length of the cached documents in characters
         * @since 6.0.0
         */
        public void setMaximumWeight(long maximumWeight) {
            if (maximumWeight < 1) {
                throw new IllegalArgumentException("graphql.execution.document-cache.maximum-weight must be at least 1");
            }
            this.maximumWeight = maximumWeight;
        }

        /**
         * @return the maximum length, in characters, of a document that may be cached
         * @since 6.0.0
         */
        public int getMaximumDocumentLength() {
            return maximumDocumentLength;
        }

        /**
         * Sets the maximum length, in characters, of a document that may be cached. Longer
         * documents are still parsed and validated, but not kept in memory.
         * Default {@value #DEFAULT_MAXIMUM_DOCUMENT_LENGTH}.
         *
         * @param maximumDocumentLength the maximum document length in characters
         * @since 6.0.0
         */
        public void setMaximumDocumentLength(int maximumDocumentLength) {
            if (maximumDocumentLength < 1) {
                throw new IllegalArgumentException("graphql.execution.document-cache.maximum-document-length must be at least 1");
            }
            this.maximumDocumentLength = maximumDocumentLength;
        }
    }

    /**
     * Limits on the documents a request may execute, and on the errors of its result. A limit set
     * to zero or less is disabled, which properties files and environment variables, which cannot
     * express {@code null}, can set too.
     */
    @ConfigurationProperties(LimitsConfiguration.PREFIX)
    @RequiresGraphQL
    public static class LimitsConfiguration {

        /**
         * The prefix of the limits configuration properties.
         */
        public static final String PREFIX = "limits";

        /**
         * The default maximum depth of a selection.
         */
        public static final int DEFAULT_MAX_DEPTH = 15;

        /**
         * The default maximum complexity of a document.
         */
        public static final int DEFAULT_MAX_COMPLEXITY = 500;

        /**
         * The default maximum number of tokens in a document, GraphQL Java's operation parser limit.
         */
        public static final int DEFAULT_MAX_TOKENS = 15_000;

        /**
         * The default maximum length, in characters, of a document.
         */
        public static final int DEFAULT_MAX_DOCUMENT_LENGTH = 100_000;

        /**
         * The default maximum number of errors in a result.
         */
        public static final int DEFAULT_MAX_ERRORS = 100;

        private @Nullable Integer maxDepth = DEFAULT_MAX_DEPTH;
        private @Nullable Integer maxComplexity = DEFAULT_MAX_COMPLEXITY;
        private @Nullable Integer maxTokens = DEFAULT_MAX_TOKENS;
        private @Nullable Integer maxDocumentLength = DEFAULT_MAX_DOCUMENT_LENGTH;
        private @Nullable Integer maxErrors = DEFAULT_MAX_ERRORS;
        private FragmentCounting countFragments = FragmentCounting.EXPANDED;
        private boolean observeOnly;
        private boolean observeOnlyDepth;
        private boolean observeOnlyComplexity;

        /**
         * @return the maximum depth of a selection, or {@code null} for no limit
         */
        public @Nullable Integer getMaxDepth() {
            return maxDepth;
        }

        /**
         * Sets the maximum depth of a selection. A deeper document fails before it executes. Zero
         * or less, or {@code null}, disables the limit. Default {@value #DEFAULT_MAX_DEPTH}.
         *
         * @param maxDepth the maximum depth
         */
        public void setMaxDepth(@Nullable Integer maxDepth) {
            this.maxDepth = enabled(maxDepth);
        }

        /**
         * @return the maximum complexity of a document, or {@code null} for no limit
         */
        public @Nullable Integer getMaxComplexity() {
            return maxComplexity;
        }

        /**
         * Sets the maximum complexity of a document, where each field counts one. A more complex
         * document fails before it executes. Zero or less, or {@code null}, disables the limit.
         * Default {@value #DEFAULT_MAX_COMPLEXITY}.
         *
         * @param maxComplexity the maximum complexity
         */
        public void setMaxComplexity(@Nullable Integer maxComplexity) {
            this.maxComplexity = enabled(maxComplexity);
        }

        /**
         * @return the maximum number of tokens in a document, or {@code null} for no limit
         */
        public @Nullable Integer getMaxTokens() {
            return maxTokens;
        }

        /**
         * Sets the maximum number of grammar tokens in a document; parsing stops beyond it. Zero or
         * less, or {@code null}, disables the limit. Default {@value #DEFAULT_MAX_TOKENS}, GraphQL
         * Java's operation parser limit.
         *
         * @param maxTokens the maximum number of tokens
         */
        public void setMaxTokens(@Nullable Integer maxTokens) {
            this.maxTokens = enabled(maxTokens);
        }

        /**
         * @return the maximum length, in characters, of a document, or {@code null} for no limit
         * @since 6.0.0
         */
        public @Nullable Integer getMaxDocumentLength() {
            return maxDocumentLength;
        }

        /**
         * Sets the maximum length, in characters, of a document. A longer document is not parsed,
         * and the request fails with an error classified {@code BAD_REQUEST}. Zero or less, or
         * {@code null}, disables the limit, which leaves GraphQL Java's own limit of 1048576
         * characters. Default {@value #DEFAULT_MAX_DOCUMENT_LENGTH}.
         *
         * @param maxDocumentLength the maximum length in characters
         * @since 6.0.0
         */
        public void setMaxDocumentLength(@Nullable Integer maxDocumentLength) {
            this.maxDocumentLength = enabled(maxDocumentLength);
        }

        /**
         * @return the maximum number of errors in a result, or {@code null} for no limit
         * @since 6.0.0
         */
        public @Nullable Integer getMaxErrors() {
            return maxErrors;
        }

        /**
         * Sets the maximum number of errors in a result. The errors beyond it are replaced with one
         * error, classified {@code TOO_MANY_ERRORS}, that says how many were dropped. Zero or less,
         * or {@code null}, disables the limit. Default {@value #DEFAULT_MAX_ERRORS}.
         *
         * @param maxErrors the maximum number of errors
         * @since 6.0.0
         */
        public void setMaxErrors(@Nullable Integer maxErrors) {
            this.maxErrors = enabled(maxErrors);
        }

        /**
         * @return how fragment spreads are counted when measuring depth and complexity
         * @since 6.0.0
         */
        public FragmentCounting getCountFragments() {
            return countFragments;
        }

        /**
         * Sets how fragment spreads are counted when measuring query depth and complexity. Default
         * {@code expanded}, which counts every spread so reused fragments cannot
         * bypass limits.
         *
         * @param countFragments the fragment counting mode
         * @since 6.0.0
         */
        public void setCountFragments(FragmentCounting countFragments) {
            this.countFragments = Objects.requireNonNull(countFragments, "countFragments");
        }

        /**
         * @return whether both depth and complexity limits run in observe-only mode
         * @since 6.0.0
         */
        public boolean isObserveOnly() {
            return observeOnly;
        }

        /**
         * Sets whether both depth and complexity limits run in observe-only mode: operations
         * exceeding the configured limit are logged and reported to
         * {@code GraphQLProtectionListener} beans instead of rejected. Default {@code false}.
         *
         * @param observeOnly whether to observe limits without rejecting
         * @since 6.0.0
         */
        public void setObserveOnly(boolean observeOnly) {
            this.observeOnly = observeOnly;
        }

        /**
         * @return whether the depth limit runs in observe-only mode
         * @since 6.0.0
         */
        public boolean isObserveOnlyDepth() {
            return observeOnly || observeOnlyDepth;
        }

        /**
         * Sets whether the depth limit runs in observe-only mode. Default {@code false}.
         *
         * @param observeOnlyDepth whether to observe depth without rejecting
         * @since 6.0.0
         */
        public void setObserveOnlyDepth(boolean observeOnlyDepth) {
            this.observeOnlyDepth = observeOnlyDepth;
        }

        /**
         * @return whether the complexity limit runs in observe-only mode
         * @since 6.0.0
         */
        public boolean isObserveOnlyComplexity() {
            return observeOnly || observeOnlyComplexity;
        }

        /**
         * Sets whether the complexity limit runs in observe-only mode. Default {@code false}.
         *
         * @param observeOnlyComplexity whether to observe complexity without rejecting
         * @since 6.0.0
         */
        public void setObserveOnlyComplexity(boolean observeOnlyComplexity) {
            this.observeOnlyComplexity = observeOnlyComplexity;
        }

        private static @Nullable Integer enabled(@Nullable Integer limit) {
            return limit == null || limit < 1 ? null : limit;
        }

        /**
         * How fragment spreads are counted when measuring query depth and complexity.
         *
         * @since 6.0.0
         */
        public enum FragmentCounting {
            /**
             * Counts every fragment spread using memoised traversal so reused fragments cannot
             * bypass limits.
             */
            EXPANDED,

            /**
             * Expands each named fragment definition at most once per operation, matching GraphQL
             * Java's built-in {@code MaxQueryDepthInstrumentation} and
             * {@code MaxQueryComplexityInstrumentation}.
             */
            DEDUPLICATED
        }
    }

    /**
     * Configuration of how exceptions thrown while fetching data are reported.
     */
    @ConfigurationProperties(ErrorsConfiguration.PREFIX)
    @RequiresGraphQL
    public static class ErrorsConfiguration {

        /**
         * The prefix of the errors configuration properties.
         */
        public static final String PREFIX = "errors";

        /**
         * The default message of an error whose exception message is hidden.
         */
        public static final String DEFAULT_MESSAGE = "Internal server error";

        private List<String> showMessagesFor = List.of();
        private List<String> hideMessagesFor = List.of();
        private String defaultMessage = DEFAULT_MESSAGE;
        private boolean codeExtension;

        /**
         * @return the exception types whose messages are reported to clients
         */
        public List<String> getShowMessagesFor() {
            return showMessagesFor;
        }

        /**
         * Sets the exception types, by fully qualified class name, whose messages are reported to
         * clients. Subclasses match too. Other exceptions are reported with the
         * default message, unless they implement
         * GraphQLError or a GraphQLExceptionResolver handles them.
         *
         * @param showMessagesFor the exception class names
         */
        public void setShowMessagesFor(List<String> showMessagesFor) {
            this.showMessagesFor = List.copyOf(showMessagesFor);
        }

        /**
         * @return the exception types whose messages are never reported to clients
         */
        public List<String> getHideMessagesFor() {
            return hideMessagesFor;
        }

        /**
         * Sets the exception types, by fully qualified class name, whose messages are never
         * reported, even when a type in show-messages-for matches. Subclasses match too.
         *
         * @param hideMessagesFor the exception class names
         */
        public void setHideMessagesFor(List<String> hideMessagesFor) {
            this.hideMessagesFor = List.copyOf(hideMessagesFor);
        }

        /**
         * @return the message of an error whose exception message is hidden
         */
        public String getDefaultMessage() {
            return defaultMessage;
        }

        /**
         * Sets the message of an error whose exception message is hidden. Default
         * Internal server error.
         *
         * @param defaultMessage the message
         */
        public void setDefaultMessage(String defaultMessage) {
            this.defaultMessage = Objects.requireNonNull(defaultMessage, "defaultMessage");
        }

        /**
         * @return whether each error's classification is mirrored into {@code extensions.code}
         * @since 6.0.0
         */
        public boolean isCodeExtension() {
            return codeExtension;
        }

        /**
         * Sets whether each error's {@code ErrorClassification} is mirrored into
         * {@code extensions.code} when not already set. Useful for clients migrating from
         * libraries that inspect {@code extensions.code} instead of
         * {@code extensions.classification}. Default {@code false}.
         *
         * @param codeExtension whether to populate {@code extensions.code}
         * @since 6.0.0
         */
        public void setCodeExtension(boolean codeExtension) {
            this.codeExtension = codeExtension;
        }
    }

    /**
     * Configuration of who may query the {@code __schema} and {@code __type} introspection
     * fields. A request that may not is answered with an error for them; {@code __typename}
     * stays available.
     *
     * @since 6.0.0
     */
    @ConfigurationProperties(IntrospectionConfiguration.PREFIX)
    @RequiresGraphQL
    public static class IntrospectionConfiguration implements Toggleable {

        /**
         * The prefix of the introspection configuration properties.
         */
        public static final String PREFIX = "introspection";

        private boolean enabled = true;
        private List<String> roles = List.of();

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether the schema may be introspected. Default true. GraphiQL and other
         * tools that read the schema need it.
         *
         * @param enabled whether the schema may be introspected
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * @return the roles of which a user needs one to introspect the schema, empty for anyone
         */
        public List<String> getRoles() {
            return roles;
        }

        /**
         * Sets the roles of which a user needs one to introspect the schema. Default empty, for
         * anyone. The roles are found by the GraphQLRolesResolver bean, which Micronaut
         * Security provides.
         *
         * @param roles the roles
         */
        public void setRoles(List<String> roles) {
            this.roles = List.copyOf(roles);
        }
    }

    /**
     * Configuration of incremental delivery: the {@code @defer} directive of the
     * <a href="https://github.com/graphql/graphql-spec/pull/742">incremental delivery RFC</a>, with
     * which a client asks for some fragments of a result to be sent after the rest. It relies on
     * the experimental support of GraphQL Java, and is off by default.
     *
     * @since 6.0.0
     */
    @ConfigurationProperties(IncrementalConfiguration.PREFIX)
    @RequiresGraphQL
    public static class IncrementalConfiguration implements Toggleable {

        /**
         * The prefix of the incremental delivery configuration properties.
         */
        public static final String PREFIX = "incremental";

        private boolean enabled;

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether a fragment that an operation defers with @defer is delivered after the
         * initial result: over graphql-ws, as server-sent events, and as a multipart/mixed
         * response to an HTTP request that accepts one. Default false: GraphQL Java declares the
         * directive @defer in every schema, and runs a deferred fragment with the rest of the
         * operation, in a single result.
         *
         * @param enabled whether incremental delivery is enabled
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
