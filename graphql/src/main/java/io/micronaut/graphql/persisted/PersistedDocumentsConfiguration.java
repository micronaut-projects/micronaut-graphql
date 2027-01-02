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

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.util.Toggleable;
import io.micronaut.graphql.GraphQLExecutionConfiguration;
import io.micronaut.graphql.GraphQLConfiguration;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * The configuration of persisted documents.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@ConfigurationProperties(PersistedDocumentsConfiguration.PREFIX)
public class PersistedDocumentsConfiguration implements Toggleable {

    /**
     * The prefix of the configuration.
     */
    public static final String PREFIX = GraphQLConfiguration.PREFIX + ".persisted-documents";

    /**
     * The property that turns persisted documents on.
     */
    public static final String ENABLED_CONFIG = PREFIX + ".enabled";

    /**
     * The property that allows only trusted documents to be executed, which turns persisted
     * documents on.
     */
    public static final String TRUSTED_ONLY_CONFIG = PREFIX + ".trusted-only";

    /**
     * The manifest that is read when no manifest is configured, if it exists.
     */
    public static final String DEFAULT_MANIFEST = "classpath:META-INF/graphql/persisted-documents.json";

    private @Nullable Boolean enabled;
    private @Nullable List<String> manifests;
    private boolean trustedOnly;
    private boolean validate = true;
    private AutomaticConfiguration automatic = new AutomaticConfiguration();

    /**
     * @return whether persisted documents are turned on. Default {@code false}, or {@code true}
     * when only trusted documents may be executed
     */
    @Override
    public boolean isEnabled() {
        return enabled != null ? enabled : trustedOnly;
    }

    /**
     * Sets whether persisted documents are turned on. Default {@code false}, or {@code true} when
     * {@code trusted-only} is {@code true}, which cannot be combined with {@code false}.
     *
     * @param enabled whether persisted documents are turned on
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * @return the manifests of the documents the application trusts, such as
     * {@code classpath:graphql/persisted-documents.json}, or {@code null} to read
     * {@value #DEFAULT_MANIFEST} if it exists
     */
    public @Nullable List<String> getManifests() {
        return manifests;
    }

    /**
     * Sets the manifests of the documents the application trusts. Each configured location must
     * exist. By default, classpath:META-INF/graphql/persisted-documents.json is read if it exists.
     *
     * @param manifests the manifests of the documents the application trusts, each of which must exist
     */
    public void setManifests(@Nullable List<String> manifests) {
        this.manifests = manifests;
    }

    /**
     * @return whether a request may only execute a trusted document, one of the manifests or of
     * another PersistedDocumentStore bean: one it names by its identifier, or one it sends whose
     * SHA-256 hash is the identifier of a trusted document. Default false
     */
    public boolean isTrustedOnly() {
        return trustedOnly;
    }

    /**
     * Sets whether requests may execute only trusted documents, those of the manifests and of the
     * other PersistedDocumentStore beans, which turns persisted documents on. Default false.
     *
     * @param trustedOnly whether a request may only execute a trusted document
     */
    public void setTrustedOnly(boolean trustedOnly) {
        this.trustedOnly = trustedOnly;
    }

    /**
     * @return whether the documents of the manifests are validated against the schema when the
     * application starts, which fails to start if one is not valid. Default {@code true}
     */
    public boolean isValidate() {
        return validate;
    }

    /**
     * Sets whether the documents of the manifests are validated against the schema on startup.
     * Default {@code true}.
     *
     * @param validate whether the documents of the manifests are validated when the application starts
     */
    public void setValidate(boolean validate) {
        this.validate = validate;
    }

    /**
     * Fails when only trusted documents may be executed, but persisted documents are turned off,
     * which would execute any document.
     *
     * @throws ConfigurationException if {@code trusted-only} is {@code true} and {@code enabled} is {@code false}
     */
    void requireEnabledIfTrustedOnly() {
        if (trustedOnly && Boolean.FALSE.equals(enabled)) {
            throw new ConfigurationException(TRUSTED_ONLY_CONFIG + " is true, which requires persisted documents, but "
                    + ENABLED_CONFIG + " is false. Remove " + ENABLED_CONFIG + ", or set it to true, to execute only trusted documents");
        }
    }

    /**
     * @return the configuration of automatic persisted queries
     */
    public AutomaticConfiguration getAutomatic() {
        return automatic;
    }

    /**
     * Sets the automatic persisted queries configuration.
     *
     * @param automatic the configuration of automatic persisted queries
     */
    public void setAutomatic(AutomaticConfiguration automatic) {
        this.automatic = automatic;
    }

    /**
     * The configuration of automatic persisted queries, which a client registers by sending a
     * document with its hash, and then sends by its hash alone.
     */
    @ConfigurationProperties("automatic")
    public static class AutomaticConfiguration implements Toggleable {

        /**
         * The default number of documents that are kept.
         */
        public static final int DEFAULT_MAX_SIZE = 1000;

        /**
         * The default maximum document length eligible for automatic persisted query registration.
         */
        public static final int DEFAULT_MAX_DOCUMENT_LENGTH =
                GraphQLExecutionConfiguration.DocumentCacheConfiguration.DEFAULT_MAXIMUM_DOCUMENT_LENGTH;

        /**
         * The default maximum total length, in characters, of the documents that are kept.
         */
        public static final long DEFAULT_MAX_WEIGHT =
                GraphQLExecutionConfiguration.DocumentCacheConfiguration.DEFAULT_MAXIMUM_WEIGHT;

        private boolean enabled = true;
        private int maxSize = DEFAULT_MAX_SIZE;
        private long maxWeight = DEFAULT_MAX_WEIGHT;
        private int maxDocumentLength = DEFAULT_MAX_DOCUMENT_LENGTH;

        /**
         * @return the configured flag for whether clients may register documents. Default
         * {@code true}. It is returned as configured even when {@code trusted-only} is
         * {@code true}: only trusted documents may then be executed, and no client registers a
         * document, whatever this flag says
         */
        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * Sets whether automatic persisted queries may register documents dynamically.
         * Default {@code true}. When {@code trusted-only} is {@code true}, no client registers a
         * document, whatever this is set to, and {@link #isEnabled()} still returns the value set.
         *
         * @param enabled whether clients may register documents
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * @return how many registered documents are kept: the least recently used is dropped
         * first. Default {@value #DEFAULT_MAX_SIZE}
         */
        public int getMaxSize() {
            return maxSize;
        }

        /**
         * Sets the maximum number of dynamically registered APQ documents to keep in memory.
         * Non-positive values disable in-memory APQ caching. Default {@value #DEFAULT_MAX_SIZE}.
         *
         * @param maxSize how many registered documents are kept
         */
        public void setMaxSize(int maxSize) {
            this.maxSize = maxSize;
        }

        /**
         * @return the maximum total length, in characters, of the registered documents that are
         * kept: the least recently used is dropped first. Default {@value #DEFAULT_MAX_WEIGHT}
         */
        public long getMaxWeight() {
            return maxWeight;
        }

        /**
         * Sets the maximum total length, in characters, of the dynamically registered APQ documents
         * to keep in memory. No more than {@code max-size} documents are kept either. A document
         * that is longer than the total is rejected as one longer than {@code max-document-length}
         * is. Default {@value #DEFAULT_MAX_WEIGHT}.
         *
         * @param maxWeight the maximum total length of the registered documents
         */
        public void setMaxWeight(long maxWeight) {
            if (maxWeight <= 0) {
                throw new IllegalArgumentException("graphql.persisted-documents.automatic.max-weight must be positive");
            }
            this.maxWeight = maxWeight;
        }

        /**
         * @return the maximum length of a document registered via automatic persisted queries.
         * Default {@value #DEFAULT_MAX_DOCUMENT_LENGTH}
         */
        public int getMaxDocumentLength() {
            return maxDocumentLength;
        }

        /**
         * Sets the maximum length in characters of a document registered via automatic persisted queries.
         * Default {@value #DEFAULT_MAX_DOCUMENT_LENGTH}.
         *
         * @param maxDocumentLength the maximum document length
         */
        public void setMaxDocumentLength(int maxDocumentLength) {
            if (maxDocumentLength <= 0) {
                throw new IllegalArgumentException("graphql.persisted-documents.automatic.max-document-length must be positive");
            }
            this.maxDocumentLength = maxDocumentLength;
        }
    }
}
