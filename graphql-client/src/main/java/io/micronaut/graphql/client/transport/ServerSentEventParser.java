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
package io.micronaut.graphql.client.transport;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Reads the events of a server-sent event stream, from its chunks, as the
 * <a href="https://html.spec.whatwg.org/multipage/server-sent-events.html#event-stream-interpretation">specification</a>
 * interprets them, without the fields that GraphQL does not use: a line ends with a carriage
 * return, a line feed or both, wherever the chunks split, and an event is dispatched at the blank
 * line that ends it, so that an event the stream ends in the middle of is discarded. The bytes of the
 * lines of an event, without their line breaks, are bounded, whatever their fields, so that a stream
 * that never ends a line or an event fails.
 */
final class ServerSentEventParser {

    private static final int MAX_RETAINED_LINE_SIZE = 4096;

    private ByteArrayOutputStream line = new ByteArrayOutputStream();
    private final int maxEventSize;
    private int eventSize;
    private boolean afterCarriageReturn;
    private boolean firstLine = true;
    private String name = "";
    private StringBuilder data = new StringBuilder();

    /**
     * A parser of events of at most {@link io.micronaut.graphql.client.GraphQLClientConfiguration#DEFAULT_MAX_EVENT_SIZE} bytes.
     */
    ServerSentEventParser() {
        this(io.micronaut.graphql.client.GraphQLClientConfiguration.DEFAULT_MAX_EVENT_SIZE);
    }

    /**
     * @param maxEventSize the most bytes of an event
     */
    ServerSentEventParser(int maxEventSize) {
        this.maxEventSize = maxEventSize;
    }

    /**
     * @param chunk the next bytes of the stream
     * @return the events that the chunk completes
     * @throws IllegalStateException if an event is longer than the maximum
     */
    List<ServerSentEvent> feed(byte[] chunk) {
        List<ServerSentEvent> events = new ArrayList<>(1);
        for (byte b : chunk) {
            if (afterCarriageReturn) {
                afterCarriageReturn = false;
                if (b == '\n') {
                    // the line feed of a carriage return and line feed, which ended the line already
                    continue;
                }
            }
            if (b == '\r' || b == '\n') {
                afterCarriageReturn = b == '\r';
                // a line is decoded whole, as a line break is never part of a multi-byte character
                // every line of the event counts, whatever its field, up to the blank line that ends it
                eventSize += line.size();
                line(line.toString(StandardCharsets.UTF_8), events);
                if (line.size() > MAX_RETAINED_LINE_SIZE) {
                    // shrink buffer back after a large event line so peak size is not retained forever
                    line = new ByteArrayOutputStream();
                } else {
                    line.reset();
                }
            } else {
                if (eventSize + line.size() >= maxEventSize) {
                    throw new IllegalStateException("A server-sent event of the GraphQL subscription is longer than " + maxEventSize
                        + " bytes, the maximum that graphql.client.max-event-size sets");
                }
                line.write(b);
            }
        }
        return events;
    }

    private void line(String text, List<ServerSentEvent> events) {
        if (firstLine) {
            firstLine = false;
            if (text.startsWith("\uFEFF")) {
                text = text.substring(1);
            }
        }
        if (text.isEmpty()) {
            dispatch(events);
            return;
        }
        if (text.startsWith(":")) {
            // a comment, such as a keep-alive
            return;
        }
        int colon = text.indexOf(':');
        String field = colon < 0 ? text : text.substring(0, colon);
        String value = colon < 0 ? "" : text.substring(colon + 1);
        if (value.startsWith(" ")) {
            value = value.substring(1);
        }
        if (field.equals("event")) {
            name = value;
        } else if (field.equals("data")) {
            data.append(value).append('\n');
        }
    }

    private void dispatch(List<ServerSentEvent> events) {
        eventSize = 0;
        if (!data.isEmpty()) {
            // the line feed after the last line of data is not part of the data
            events.add(new ServerSentEvent(name.isEmpty() ? "message" : name, data.substring(0, data.length() - 1)));
        }
        name = "";
        data = new StringBuilder();
    }

    /**
     * An event of a stream.
     *
     * @param name the name of the event
     * @param data its data
     */
    record ServerSentEvent(String name, String data) {
    }
}
