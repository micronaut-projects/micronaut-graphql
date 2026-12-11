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

import io.micronaut.core.annotation.Nullable;

/**
 * The documents that the application trusts, by identifier. A request may name one by its
 * identifier, in the {@code documentId} parameter, or by its SHA-256 hash, as an automatic
 * persisted query does. The default store reads the manifests of
 * {@link PersistedDocumentsConfiguration#getManifests()}. Provide a bean of this type to find
 * the documents elsewhere, such as in a database.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@FunctionalInterface
public interface PersistedDocumentStore {

    /**
     * Finds a trusted document.
     *
     * @param id the identifier of the document. An identifier that is a SHA-256 hash is given as
     *           its lowercase hexadecimal digest, without a {@code sha256:} prefix
     * @return the document, or {@code null} if there is none with the identifier
     */
    @Nullable String find(String id);
}
