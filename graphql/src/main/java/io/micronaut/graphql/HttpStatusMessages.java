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

import io.micronaut.core.annotation.Internal;
import io.micronaut.http.exceptions.HttpStatusException;

/**
 * The message that a client is told for an {@link HttpStatusException} that refuses a request,
 * over HTTP and over graphql-ws alike.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
public final class HttpStatusMessages {

    private HttpStatusMessages() {
    }

    /**
     * The message of an {@link HttpStatusException}: the message it was given, or else its body
     * when that is text, or else the reason phrase of its status. An exception made with a body,
     * such as {@code new HttpStatusException(FORBIDDEN, body)}, has no message.
     *
     * @param statusException the exception
     * @return the message to tell the client
     */
    public static String message(HttpStatusException statusException) {
        String message = statusException.getMessage();
        if (message != null) {
            return message;
        }
        Object body = statusException.getBody().orElse(null);
        if (body instanceof CharSequence text) {
            return text.toString();
        }
        return statusException.getStatus().getReason();
    }
}
