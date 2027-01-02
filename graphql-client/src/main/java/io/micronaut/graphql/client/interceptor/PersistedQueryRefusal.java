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
package io.micronaut.graphql.client.interceptor;

import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * Why a service did not run an operation that it was sent with the hash of its document.
 *
 * @since 6.0.0
 */
enum PersistedQueryRefusal {

    /**
     * The service does not have the document.
     */
    NOT_FOUND("PersistedQueryNotFound", "PERSISTED_QUERY_NOT_FOUND", "PersistedQueryNotFound"),

    /**
     * The service takes no hashes from clients.
     */
    NOT_SUPPORTED("PersistedQueryNotSupported", "PERSISTED_QUERY_NOT_SUPPORTED", "PERSISTED_DOCUMENT_NOT_SUPPORTED",
        "PersistedQueryNotSupported");

    private final String message;
    private final Set<String> codes;

    /**
     * @param message the message of the error, the same for every service
     * @param codes   its codes: those of this repository's server, and Apollo's
     */
    PersistedQueryRefusal(String message, String... codes) {
        this.message = message;
        this.codes = Set.of(codes);
    }

    /**
     * @param response a response
     * @return why the service did not run the operation, or null if it ran it, or failed otherwise
     */
    static @Nullable PersistedQueryRefusal of(@Nullable JsonNode response) {
        // the operation ran, at least in part, if there is data, even a data of null, which a failed
        // non-null field may leave after a mutation's side effect: a field error of that name is the
        // operation's own, and sending it again could run a mutation twice. A document the server
        // refuses fails before execution, without data
        if (response == null || !response.isObject() || response.get("data") != null) {
            return null;
        }
        JsonNode errors = response.get("errors");
        if (errors == null || !errors.isArray()) {
            return null;
        }
        for (JsonNode error : errors.values()) {
            for (PersistedQueryRefusal refusal : values()) {
                if (refusal.isReasonOf(error)) {
                    return refusal;
                }
            }
        }
        return null;
    }

    private boolean isReasonOf(JsonNode error) {
        if (!error.isObject() || error.get("path") != null) {
            // the error of a field, which only an execution has
            return false;
        }
        JsonNode text = error.get("message");
        if (text != null && text.isString() && message.equals(text.getStringValue())) {
            return true;
        }
        JsonNode extensions = error.get("extensions");
        JsonNode code = extensions != null && extensions.isObject() ? extensions.get("code") : null;
        // the code decides, whatever the message says
        return code != null && code.isString() && codes.contains(code.getStringValue());
    }
}
