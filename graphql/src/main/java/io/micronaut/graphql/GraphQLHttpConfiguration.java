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
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.util.Toggleable;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Configuration of how the GraphQL HTTP endpoint accepts requests.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@ConfigurationProperties(GraphQLHttpConfiguration.PREFIX)
@RequiresGraphQL
public class GraphQLHttpConfiguration {

    /**
     * The prefix of the GraphQL HTTP configuration properties.
     */
    public static final String PREFIX = GraphQLConfiguration.PREFIX + ".http";

    /**
     * The default status of a response that has both data and errors.
     */
    public static final int DEFAULT_PARTIAL_SUCCESS_STATUS = 200;

    /**
     * The default HTTP status of an operation timeout response.
     */
    public static final int DEFAULT_EXECUTION_TIMEOUT_STATUS = 503;

    private BatchingConfiguration batching = new BatchingConfiguration();
    private MultipartConfiguration multipart = new MultipartConfiguration();
    private SseConfiguration sse = new SseConfiguration();
    private int partialSuccessStatus = DEFAULT_PARTIAL_SUCCESS_STATUS;
    private int executionTimeoutStatus = DEFAULT_EXECUTION_TIMEOUT_STATUS;
    private @Nullable Integer executionRejectedStatus;
    private boolean legacyStatusCodes;
    private boolean legacyContentTypes;

    /**
     * @return whether {@code POST} requests may send the document as an {@code application/graphql}
     * body or in the {@code query} query parameter
     * @since 6.0.0
     */
    public boolean isLegacyContentTypes() {
        return legacyContentTypes;
    }

    /**
     * Sets whether POST requests may send the document as an application/graphql
     * body, or in the query parameter named query with an application/graphql content
     * type. The GraphQL over HTTP specification defines only application/json, and warns
     * that other request types can be insecure. Default false.
     *
     * @param legacyContentTypes whether application/graphql requests are accepted
     * @since 6.0.0
     */
    public void setLegacyContentTypes(boolean legacyContentTypes) {
        this.legacyContentTypes = legacyContentTypes;
    }

    /**
     * @return the status of a response that has both data and errors
     * @since 6.0.0
     */
    public int getPartialSuccessStatus() {
        return partialSuccessStatus;
    }

    /**
     * Sets the status of a response that has both data and errors. The GraphQL over HTTP draft
     * recommends 294, but clients that predate it may treat an unknown status as an error.
     * Default 200.
     *
     * @param partialSuccessStatus a 2xx status that allows a body, so not 204 or 205
     * @since 6.0.0
     */
    public void setPartialSuccessStatus(int partialSuccessStatus) {
        if (partialSuccessStatus < 200 || partialSuccessStatus > 299) {
            throw new ConfigurationException("graphql.http.partial-success-status must be a 2xx status, not " + partialSuccessStatus);
        }
        if (partialSuccessStatus == 204 || partialSuccessStatus == 205) {
            throw new ConfigurationException("graphql.http.partial-success-status must allow a response body, which "
                    + partialSuccessStatus + " does not, so the data and errors of a partial success can be sent");
        }
        this.partialSuccessStatus = partialSuccessStatus;
    }

    /**
     * @return the HTTP status code returned when an operation times out
     * @since 6.0.0
     */
    public int getExecutionTimeoutStatus() {
        return executionTimeoutStatus;
    }

    /**
     * Sets the HTTP status code returned when an operation times out (for example {@code 504} or
     * {@code 200}). Default {@value #DEFAULT_EXECUTION_TIMEOUT_STATUS}.
     *
     * @param executionTimeoutStatus an HTTP status in {@code 200..599} that allows a body
     * @since 6.0.0
     */
    public void setExecutionTimeoutStatus(int executionTimeoutStatus) {
        validateBodyStatus("graphql.http.execution-timeout-status", executionTimeoutStatus);
        this.executionTimeoutStatus = executionTimeoutStatus;
    }

    /**
     * @return the HTTP status code returned when execution is rejected by an executor, or
     * {@code null} to use the default {@code 500}
     * @since 6.0.0
     */
    public @Nullable Integer getExecutionRejectedStatus() {
        return executionRejectedStatus;
    }

    /**
     * Sets the HTTP status code returned when an executor rejects execution (for example
     * {@code 503}). When unset, the default {@code 500} status is used.
     *
     * @param executionRejectedStatus an HTTP status in {@code 200..599} that allows a body, or {@code null}
     * @since 6.0.0
     */
    public void setExecutionRejectedStatus(@Nullable Integer executionRejectedStatus) {
        if (executionRejectedStatus != null) {
            validateBodyStatus("graphql.http.execution-rejected-status", executionRejectedStatus);
        }
        this.executionRejectedStatus = executionRejectedStatus;
    }

    private static void validateBodyStatus(String property, int status) {
        if (status < 200 || status > 599) {
            throw new ConfigurationException(property + " must be an HTTP status between 200 and 599, not " + status);
        }
        if (status == 204 || status == 205 || status == 304) {
            throw new ConfigurationException(property + " must allow a response body, which " + status + " does not");
        }
    }

    /**
     * @return whether requests answered with {@code application/json} get status {@code 200} when
     * they fail once executed, as before 6.0
     * @since 6.0.0
     */
    public boolean isLegacyStatusCodes() {
        return legacyStatusCodes;
    }

    /**
     * Sets whether requests are answered as before 6.0, for clients that read errors only from a
     * 200 response. A client that sends no Accept header, or that does not name
     * application/graphql-response+json and accepts application/json at least as much, as with a
     * wildcard such as application/*, gets application/json. A request answered with application/json gets
     * status 200 with its errors when it fails once executed, for example when its document does
     * not parse or validate, and when a POST has no query, which versions before 6.0 executed as
     * an empty document. A request that is not well-formed HTTP keeps its 4xx status. Default false.
     *
     * @param legacyStatusCodes whether requests answered with {@code application/json} get status
     * {@code 200} when they fail once executed
     * @since 6.0.0
     */
    public void setLegacyStatusCodes(boolean legacyStatusCodes) {
        this.legacyStatusCodes = legacyStatusCodes;
    }

    /**
     * Returns the configuration of batched requests.
     *
     * @return the batching configuration
     */
    public BatchingConfiguration getBatching() {
        return batching;
    }

    /**
     * Sets the configuration of batched requests.
     *
     * @param batching the batching configuration
     */
    public void setBatching(BatchingConfiguration batching) {
        this.batching = batching;
    }

    /**
     * Returns the configuration of multipart requests.
     *
     * @return the multipart configuration
     */
    public MultipartConfiguration getMultipart() {
        return multipart;
    }

    /**
     * Sets the configuration of multipart requests.
     *
     * @param multipart the multipart configuration
     */
    public void setMultipart(MultipartConfiguration multipart) {
        this.multipart = multipart;
    }

    /**
     * Returns the configuration of responses streamed as server-sent events.
     *
     * @return the server-sent events configuration
     * @since 6.0.0
     */
    public SseConfiguration getSse() {
        return sse;
    }

    /**
     * Sets the configuration of responses streamed as server-sent events.
     *
     * @param sse the server-sent events configuration
     * @since 6.0.0
     */
    public void setSse(SseConfiguration sse) {
        this.sse = sse;
    }

    /**
     * Configuration of {@code POST} requests that accept {@code text/event-stream}, whose
     * response streams the results of an operation as server-sent events, following the
     * distinct connections mode of the GraphQL over Server-Sent Events protocol.
     *
     * @since 6.0.0
     */
    @ConfigurationProperties(SseConfiguration.PREFIX)
    @RequiresGraphQL
    public static class SseConfiguration implements Toggleable {

        /**
         * The prefix of the server-sent events configuration properties.
         */
        public static final String PREFIX = "sse";

        /**
         * The default enabled value.
         */
        public static final boolean DEFAULT_ENABLED = true;

        /**
         * The default interval at which a comment is sent while no result is.
         */
        public static final Duration DEFAULT_KEEP_ALIVE = Duration.ofSeconds(30L);

        private boolean enabled = DEFAULT_ENABLED;
        private @Nullable Duration keepAlive = DEFAULT_KEEP_ALIVE;

        /**
         * Returns whether a request may ask for a stream of server-sent events.
         *
         * @return whether server-sent events are enabled
         */
        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether a request may ask for a stream of server-sent events. Default true.
         *
         * @param enabled whether server-sent events are enabled
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * Returns the interval at which a comment is sent while no result is, so that proxies
         * keep the connection open, or {@code null}, or zero, to send none.
         *
         * @return the keep-alive interval
         */
        public @Nullable Duration getKeepAlive() {
            return keepAlive;
        }

        /**
         * Sets the interval at which a comment is sent while no result is, so that proxies, and
         * the idle timeout of the server itself, keep the connection open. Zero sends none.
         * Default 30s.
         *
         * @param keepAlive the keep-alive interval
         */
        public void setKeepAlive(@Nullable Duration keepAlive) {
            this.keepAlive = keepAlive;
        }
    }

    /**
     * Configuration of requests whose JSON body is an array of operations.
     */
    @ConfigurationProperties(BatchingConfiguration.PREFIX)
    @RequiresGraphQL
    public static class BatchingConfiguration implements Toggleable {

        /**
         * The prefix of the batching configuration properties.
         */
        public static final String PREFIX = "batching";

        /**
         * The default enabled value.
         */
        public static final boolean DEFAULT_ENABLED = false;

        /**
         * The default maximum number of operations in a batch.
         */
        public static final int DEFAULT_MAX_SIZE = 10;

        private boolean enabled = DEFAULT_ENABLED;
        private int maxSize = DEFAULT_MAX_SIZE;

        /**
         * Returns whether batched requests are accepted.
         *
         * @return whether batched requests are accepted
         */
        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether batched requests are accepted. Default false.
         *
         * @param enabled whether batched requests are accepted
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * Returns the maximum number of operations in a batch.
         *
         * @return the maximum number of operations
         */
        public int getMaxSize() {
            return maxSize;
        }

        /**
         * Sets the maximum number of operations in a batch. Default 10.
         *
         * @param maxSize the maximum number of operations
         */
        public void setMaxSize(int maxSize) {
            if (maxSize < 1) {
                throw new IllegalArgumentException("graphql.http.batching.max-size must be at least 1");
            }
            this.maxSize = maxSize;
        }
    }

    /**
     * Configuration of {@code multipart/form-data} requests that follow the GraphQL multipart
     * request specification.
     */
    @ConfigurationProperties(MultipartConfiguration.PREFIX)
    @RequiresGraphQL
    public static class MultipartConfiguration implements Toggleable {

        /**
         * The prefix of the multipart configuration properties.
         */
        public static final String PREFIX = "multipart";

        /**
         * The default enabled value.
         */
        public static final boolean DEFAULT_ENABLED = false;

        /**
         * The default value of whether a preflight header is required.
         */
        public static final boolean DEFAULT_REQUIRE_PREFLIGHT_HEADER = true;

        /**
         * The default maximum number of parts accepted in a multipart request.
         */
        public static final int DEFAULT_MAX_PARTS = 100;

        /**
         * The headers that, by default, mark a multipart request as one that a browser sent only
         * after a CORS preflight.
         */
        public static final List<String> DEFAULT_PREFLIGHT_HEADERS = List.of(
            "GraphQL-Require-Preflight",
            "Apollo-Require-Preflight",
            "X-Apollo-Operation-Name"
        );

        private boolean enabled = DEFAULT_ENABLED;
        private boolean requirePreflightHeader = DEFAULT_REQUIRE_PREFLIGHT_HEADER;
        private int maxParts = DEFAULT_MAX_PARTS;
        private List<String> preflightHeaders = DEFAULT_PREFLIGHT_HEADERS;

        /**
         * Returns whether multipart requests are accepted.
         *
         * @return whether multipart requests are accepted
         */
        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether multipart requests are accepted. Default false.
         *
         * @param enabled whether multipart requests are accepted
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * Returns whether a multipart request must carry one of the preflight headers.
         *
         * @return whether a preflight header is required
         */
        public boolean isRequirePreflightHeader() {
            return requirePreflightHeader;
        }

        /**
         * Sets whether a multipart request must carry one of the preflight headers, with a
         * non-empty value. multipart/form-data is a content type that a browser sends
         * cross-origin without a CORS preflight, so without this check a page on another origin
         * can submit a mutation with the user's cookies. A browser sends a custom header only
         * after a preflight that the server's CORS configuration allowed.
         * Default true.
         *
         * @param requirePreflightHeader whether a preflight header is required
         */
        public void setRequirePreflightHeader(boolean requirePreflightHeader) {
            this.requirePreflightHeader = requirePreflightHeader;
        }

        /**
         * Returns the maximum number of parts accepted in a multipart request.
         *
         * @return the maximum number of parts
         * @since 6.0.0
         */
        public int getMaxParts() {
            return maxParts;
        }

        /**
         * Sets the maximum number of parts accepted in a multipart request. Default
         * {@value #DEFAULT_MAX_PARTS}.
         *
         * @param maxParts the maximum number of parts, at least 1
         * @since 6.0.0
         */
        public void setMaxParts(int maxParts) {
            if (maxParts < 1) {
                throw new ConfigurationException("graphql.http.multipart.max-parts must be at least 1");
            }
            this.maxParts = maxParts;
        }

        /**
         * Returns the headers, any one of which satisfies the preflight requirement.
         *
         * @return the preflight header names
         */
        public List<String> getPreflightHeaders() {
            return preflightHeaders;
        }

        /**
         * Sets the headers, any one of which satisfies the preflight requirement. Default
         * GraphQL-Require-Preflight, Apollo-Require-Preflight and
         * X-Apollo-Operation-Name.
         *
         * Only these three headers are accepted, so this setting can narrow the list but not
         * extend it. Whether a browser, extension or proxy adds some other header to a
         * cross-origin request without a CORS preflight cannot be known in general, and such a
         * header would let a cross-origin form post through. Names are matched without regard to
         * case or surrounding whitespace and stored in their canonical form.
         *
         * @param preflightHeaders the preflight header names
         * @throws ConfigurationException if the list is empty or names a header other than the
         * three above
         */
        public void setPreflightHeaders(@Nullable List<String> preflightHeaders) {
            if (preflightHeaders == null || preflightHeaders.isEmpty()) {
                throw new ConfigurationException("graphql.http.multipart.preflight-headers must name at least one header. "
                    + "Set graphql.http.multipart.require-preflight-header to false to accept multipart requests without one.");
            }
            List<String> canonical = new ArrayList<>(preflightHeaders.size());
            for (String header : preflightHeaders) {
                String match = header == null ? null : DEFAULT_PREFLIGHT_HEADERS.stream()
                    .filter(known -> known.equalsIgnoreCase(header.strip()))
                    .findFirst()
                    .orElse(null);
                if (match == null) {
                    throw new ConfigurationException("graphql.http.multipart.preflight-headers must only contain "
                        + String.join(", ", DEFAULT_PREFLIGHT_HEADERS) + ", not: " + header);
                }
                if (!canonical.contains(match)) {
                    canonical.add(match);
                }
            }
            this.preflightHeaders = List.copyOf(canonical);
        }
    }
}
