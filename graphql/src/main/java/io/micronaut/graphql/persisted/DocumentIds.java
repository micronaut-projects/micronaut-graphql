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

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The identifiers of persisted documents.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
final class DocumentIds {

    private static final String SHA256_PREFIX = "sha256:";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");

    private DocumentIds() {
    }

    /**
     * @param id an identifier, which may be a SHA-256 digest with or without a {@code sha256:} prefix
     * @return the identifier a store finds the document by: a digest as lowercase hexadecimal
     * without the prefix, any other identifier as it is
     */
    static String canonical(String id) {
        String digest = id.regionMatches(true, 0, SHA256_PREFIX, 0, SHA256_PREFIX.length()) ? id.substring(SHA256_PREFIX.length()) : id;
        return SHA256.matcher(digest).matches() ? digest.toLowerCase(Locale.ROOT) : id;
    }

    /**
     * @param id a canonical identifier
     * @return whether it is a SHA-256 digest, which must be the digest of its document
     */
    static boolean isDigest(String id) {
        return SHA256.matcher(id).matches();
    }

    /**
     * @param document a document
     * @return its SHA-256 digest, as lowercase hexadecimal
     */
    static String sha256(String document) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(document.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * @param id       a canonical identifier
     * @param document the document it names
     * @return a description of why the identifier cannot name the document, or {@code null} if it can
     */
    static @Nullable String mismatch(String id, String document) {
        if (isDigest(id)) {
            String actual = sha256(document);
            if (!id.equals(actual)) {
                return "The SHA-256 digest of the document is " + actual + ", not " + id;
            }
        }
        return null;
    }
}
