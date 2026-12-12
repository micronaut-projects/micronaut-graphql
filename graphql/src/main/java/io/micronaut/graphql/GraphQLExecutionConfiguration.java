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
import io.micronaut.core.util.Toggleable;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;

/**
 * Configuration of how GraphQL requests are executed, whatever their transport.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@ConfigurationProperties(GraphQLExecutionConfiguration.PREFIX)
public class GraphQLExecutionConfiguration {

    /**
     * The prefix of the execution configuration properties.
     */
    public static final String PREFIX = GraphQLConfiguration.PREFIX + ".execution";

    private @Nullable Duration timeout;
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
     * Sets how long an operation may run before it is cancelled and answered with an error. A
     * subscription's timeout covers only the start of the subscription. Default none.
     *
     * @param timeout the timeout
     */
    public void setTimeout(@Nullable Duration timeout) {
        this.timeout = timeout;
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
    public static class DocumentCacheConfiguration implements Toggleable {

        /**
         * The prefix of the document cache configuration properties.
         */
        public static final String PREFIX = "document-cache";

        /**
         * The default maximum number of cached documents.
         */
        public static final int DEFAULT_MAXIMUM_SIZE = 1000;

        private boolean enabled = true;
        private int maximumSize = DEFAULT_MAXIMUM_SIZE;

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether parsed and validated documents are cached. Default {@code true}.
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
         * Default {@value #DEFAULT_MAXIMUM_SIZE}.
         *
         * @param maximumSize the maximum number of cached documents
         */
        public void setMaximumSize(int maximumSize) {
            if (maximumSize < 1) {
                throw new IllegalArgumentException("graphql.execution.document-cache.maximum-size must be at least 1");
            }
            this.maximumSize = maximumSize;
        }
    }

    /**
     * Limits on the documents a request may execute.
     */
    @ConfigurationProperties(LimitsConfiguration.PREFIX)
    public static class LimitsConfiguration {

        /**
         * The prefix of the limits configuration properties.
         */
        public static final String PREFIX = "limits";

        private @Nullable Integer maxDepth;
        private @Nullable Integer maxComplexity;
        private @Nullable Integer maxTokens;

        /**
         * @return the maximum depth of a selection, or {@code null} for no limit
         */
        public @Nullable Integer getMaxDepth() {
            return maxDepth;
        }

        /**
         * Sets the maximum depth of a selection. A deeper document fails before it executes.
         * Default none.
         *
         * @param maxDepth the maximum depth
         */
        public void setMaxDepth(@Nullable Integer maxDepth) {
            this.maxDepth = maxDepth;
        }

        /**
         * @return the maximum complexity of a document, or {@code null} for no limit
         */
        public @Nullable Integer getMaxComplexity() {
            return maxComplexity;
        }

        /**
         * Sets the maximum complexity of a document, where each field counts one. A more complex
         * document fails before it executes. Default none.
         *
         * @param maxComplexity the maximum complexity
         */
        public void setMaxComplexity(@Nullable Integer maxComplexity) {
            this.maxComplexity = maxComplexity;
        }

        /**
         * @return the maximum number of tokens in a document, or {@code null} for GraphQL Java's default
         */
        public @Nullable Integer getMaxTokens() {
            return maxTokens;
        }

        /**
         * Sets the maximum number of grammar tokens in a document; parsing stops beyond it.
         * Default GraphQL Java's operation parser limit, 15000.
         *
         * @param maxTokens the maximum number of tokens
         */
        public void setMaxTokens(@Nullable Integer maxTokens) {
            this.maxTokens = maxTokens;
        }
    }

    /**
     * Configuration of how exceptions thrown while fetching data are reported.
     */
    @ConfigurationProperties(ErrorsConfiguration.PREFIX)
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

        /**
         * @return the exception types whose messages are reported to clients
         */
        public List<String> getShowMessagesFor() {
            return showMessagesFor;
        }

        /**
         * Sets the exception types, by fully qualified class name, whose messages are reported to
         * clients. Subclasses match too. Other exceptions are reported with the
         * {@link #getDefaultMessage() default message}, unless they implement
         * {@link graphql.GraphQLError} or a {@link GraphQLExceptionResolver} handles them.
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
         * reported, even when a type in {@link #getShowMessagesFor()} matches. Subclasses match too.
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
         * {@value #DEFAULT_MESSAGE}.
         *
         * @param defaultMessage the message
         */
        public void setDefaultMessage(String defaultMessage) {
            this.defaultMessage = defaultMessage;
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
         * Sets whether the schema may be introspected. Default {@code true}. GraphiQL and other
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
         * anyone. The roles are found by the {@code GraphQLRolesResolver} bean, which Micronaut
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
         * Sets whether a fragment that an operation defers with {@code @defer} is delivered after
         * the initial result: over graphql-ws, as server-sent events, and as a
         * {@code multipart/mixed} response to an HTTP request that accepts one. Default
         * {@code false}: GraphQL Java declares {@code @defer} in every schema, and runs a deferred
         * fragment with the rest of the operation, in a single result.
         *
         * @param enabled whether incremental delivery is enabled
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }
    }
}
