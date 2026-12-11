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
import io.micronaut.core.annotation.Nullable;
import io.micronaut.core.util.Toggleable;
import io.micronaut.graphql.GraphQLConfiguration;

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
     * The manifest that is read when no manifest is configured, if it exists.
     */
    public static final String DEFAULT_MANIFEST = "classpath:META-INF/graphql/persisted-documents.json";

    private boolean enabled;
    private @Nullable List<String> manifests;
    private boolean trustedOnly;
    private boolean validate = true;
    private AutomaticConfiguration automatic = new AutomaticConfiguration();

    /**
     * @return whether persisted documents are turned on. Default {@code false}
     */
    @Override
    public boolean isEnabled() {
        return enabled;
    }

    /**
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
     * @param manifests the manifests of the documents the application trusts, each of which must exist
     */
    public void setManifests(@Nullable List<String> manifests) {
        this.manifests = manifests;
    }

    /**
     * @return whether a request may only execute a document of the manifests: one it names by its
     * identifier, or one it sends whose SHA-256 hash is the identifier of a manifest document.
     * Default {@code false}
     */
    public boolean isTrustedOnly() {
        return trustedOnly;
    }

    /**
     * @param trustedOnly whether a request may only execute a document of the manifests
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
     * @param validate whether the documents of the manifests are validated when the application starts
     */
    public void setValidate(boolean validate) {
        this.validate = validate;
    }

    /**
     * @return the configuration of automatic persisted queries
     */
    public AutomaticConfiguration getAutomatic() {
        return automatic;
    }

    /**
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

        private boolean enabled = true;
        private int maxSize = DEFAULT_MAX_SIZE;

        /**
         * @return whether clients may register documents. Default {@code true}, and always
         * {@code false} when only trusted documents may be executed
         */
        @Override
        public boolean isEnabled() {
            return enabled;
        }

        /**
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
         * @param maxSize how many registered documents are kept
         */
        public void setMaxSize(int maxSize) {
            this.maxSize = maxSize;
        }
    }
}
