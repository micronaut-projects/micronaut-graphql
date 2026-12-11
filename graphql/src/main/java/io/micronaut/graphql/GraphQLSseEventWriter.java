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
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.MutableHeaders;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Produces;
import io.micronaut.http.body.MessageBodyWriter;
import io.micronaut.http.codec.CodecException;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Writes the events of a GraphQL over server-sent events response as the protocol frames them.
 * Unlike a {@code io.micronaut.http.sse.Event} with empty data, a {@code complete} event keeps
 * its empty {@code data} field, without which a client would not dispatch it.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
@Produces(MediaType.TEXT_EVENT_STREAM)
final class GraphQLSseEventWriter implements MessageBodyWriter<GraphQLSseEventWriter.SseEvent> {

    private static final Pattern LINE_BREAK = Pattern.compile("\r\n|\r|\n");

    @Override
    public boolean isWriteable(Argument<SseEvent> type, @Nullable MediaType mediaType) {
        return mediaType != null && MediaType.TEXT_EVENT_STREAM_TYPE.matches(mediaType);
    }

    @Override
    public void writeTo(Argument<SseEvent> type, MediaType mediaType, SseEvent event, MutableHeaders outgoingHeaders,
                        OutputStream outputStream) throws CodecException {
        StringBuilder frame = new StringBuilder();
        if (event.name() == null) {
            // a comment, which a client ignores: a keep-alive
            frame.append(':').append(event.data()).append('\n');
        } else {
            frame.append("event: ").append(event.name()).append('\n');
            for (String line : LINE_BREAK.split(event.data(), -1)) {
                frame.append(line.isEmpty() ? "data:" : "data: " + line).append('\n');
            }
        }
        frame.append('\n');
        try {
            outputStream.write(frame.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new CodecException("Unable to write a server-sent event: " + e.getMessage(), e);
        }
    }

    /**
     * An event of a GraphQL over server-sent events response.
     *
     * @param name the event name, or {@code null} for a comment
     * @param data the data, or the text of the comment
     */
    record SseEvent(@Nullable String name, String data) {

        static SseEvent next(String json) {
            return new SseEvent("next", json);
        }

        static SseEvent complete() {
            return new SseEvent("complete", "");
        }

        static SseEvent keepAlive() {
            return new SseEvent(null, " keep-alive");
        }
    }
}
