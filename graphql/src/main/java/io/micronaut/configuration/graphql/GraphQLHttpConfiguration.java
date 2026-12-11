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
package io.micronaut.configuration.graphql;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.util.Toggleable;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Configuration of how the GraphQL HTTP endpoint accepts requests.
 *
 * @author Graeme Rocher
 * @since 5.2.0
 */
@ConfigurationProperties(GraphQLHttpConfiguration.PREFIX)
public class GraphQLHttpConfiguration {

    /**
     * The prefix of the GraphQL HTTP configuration properties.
     */
    public static final String PREFIX = GraphQLConfiguration.PREFIX + ".http";

    private BatchingConfiguration batching = new BatchingConfiguration();
    private MultipartConfiguration multipart = new MultipartConfiguration();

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
     * Configuration of requests whose JSON body is an array of operations.
     */
    @ConfigurationProperties(BatchingConfiguration.PREFIX)
    public static class BatchingConfiguration implements Toggleable {

        /**
         * The prefix of the batching configuration properties.
         */
        public static final String PREFIX = "batching";

        /**
         * The default enabled value.
         */
        public static final boolean DEFAULT_ENABLED = true;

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
         * Sets whether batched requests are accepted. Default {@value #DEFAULT_ENABLED}.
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
         * Sets the maximum number of operations in a batch. Default {@value #DEFAULT_MAX_SIZE}.
         *
         * @param maxSize the maximum number of operations
         */
        public void setMaxSize(int maxSize) {
            this.maxSize = maxSize;
        }
    }

    /**
     * Configuration of {@code multipart/form-data} requests that follow the GraphQL multipart
     * request specification.
     */
    @ConfigurationProperties(MultipartConfiguration.PREFIX)
    public static class MultipartConfiguration implements Toggleable {

        /**
         * The prefix of the multipart configuration properties.
         */
        public static final String PREFIX = "multipart";

        /**
         * The default enabled value.
         */
        public static final boolean DEFAULT_ENABLED = true;

        /**
         * The default value of whether a preflight header is required.
         */
        public static final boolean DEFAULT_REQUIRE_PREFLIGHT_HEADER = true;

        /**
         * The headers that, by default, mark a multipart request as one that a browser sent only
         * after a CORS preflight.
         */
        public static final List<String> DEFAULT_PREFLIGHT_HEADERS = List.of(
            "GraphQL-Require-Preflight",
            "Apollo-Require-Preflight",
            "X-Apollo-Operation-Name"
        );

        /**
         * Headers that a browser may send on a cross-origin request without a CORS preflight,
         * whether set by the page or by the browser itself, such as cached Basic credentials.
         * None of them shows that a preflight took place.
         */
        private static final Set<String> NON_PREFLIGHT_HEADERS = Set.of(
            "accept",
            "accept-charset",
            "accept-encoding",
            "accept-language",
            "access-control-request-headers",
            "access-control-request-method",
            "authorization",
            "cache-control",
            "connection",
            "content-language",
            "content-length",
            "content-type",
            "cookie",
            "cookie2",
            "date",
            "dnt",
            "expect",
            "host",
            "keep-alive",
            "origin",
            "pragma",
            "priority",
            "range",
            "referer",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade",
            "upgrade-insecure-requests",
            "user-agent",
            "via"
        );

        private static final List<String> NON_PREFLIGHT_HEADER_PREFIXES = List.of("proxy-", "sec-");

        private boolean enabled = DEFAULT_ENABLED;
        private boolean requirePreflightHeader = DEFAULT_REQUIRE_PREFLIGHT_HEADER;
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
         * Sets whether multipart requests are accepted. Default {@value #DEFAULT_ENABLED}.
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
         * non-empty value. {@code multipart/form-data} is a content type that a browser sends
         * cross-origin without a CORS preflight, so without this check a page on another origin
         * can submit a mutation with the user's cookies. A browser sends a custom header only
         * after a preflight that the server's CORS configuration allowed.
         * Default {@value #DEFAULT_REQUIRE_PREFLIGHT_HEADER}.
         *
         * @param requirePreflightHeader whether a preflight header is required
         */
        public void setRequirePreflightHeader(boolean requirePreflightHeader) {
            this.requirePreflightHeader = requirePreflightHeader;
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
         * {@code GraphQL-Require-Preflight}, {@code Apollo-Require-Preflight} and
         * {@code X-Apollo-Operation-Name}.
         *
         * <p>Each header must be one that a browser sends cross-origin only after a CORS
         * preflight. A header that a page or the browser can send without one, such as
         * {@code Content-Type}, {@code Origin}, {@code Authorization} or any {@code Sec-} header,
         * is rejected, because it would let a cross-origin form post through.</p>
         *
         * @param preflightHeaders the preflight header names
         * @throws ConfigurationException if the list is empty, or a name is blank or a header
         * that does not need a preflight
         */
        public void setPreflightHeaders(List<String> preflightHeaders) {
            if (preflightHeaders == null || preflightHeaders.isEmpty()) {
                throw new ConfigurationException("graphql.http.multipart.preflight-headers must name at least one header. "
                    + "Set graphql.http.multipart.require-preflight-header to false to accept multipart requests without one.");
            }
            for (String header : preflightHeaders) {
                if (header == null || header.isBlank()) {
                    throw new ConfigurationException("graphql.http.multipart.preflight-headers must not contain a blank header name");
                }
                if (!isPreflightHeader(header)) {
                    throw new ConfigurationException("graphql.http.multipart.preflight-headers must not contain " + header
                        + ": a browser can send it cross-origin without a CORS preflight");
                }
            }
            this.preflightHeaders = List.copyOf(preflightHeaders);
        }

        private static boolean isPreflightHeader(String header) {
            String name = header.strip().toLowerCase(Locale.ROOT);
            if (NON_PREFLIGHT_HEADERS.contains(name)) {
                return false;
            }
            for (String prefix : NON_PREFLIGHT_HEADER_PREFIXES) {
                if (name.startsWith(prefix)) {
                    return false;
                }
            }
            return true;
        }
    }
}
