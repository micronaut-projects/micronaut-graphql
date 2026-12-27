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

import java.nio.charset.StandardCharsets;

/**
 * Finds the {@code complete} event of an event stream that has no {@code data} line, which some
 * servers send to end the results of an operation: the decoder of the stream drops it, as an
 * event without data is not dispatched. It reads the lines as the decoder does, from chunks of
 * any size, and keeps no more of a line than it takes to tell the event.
 */
final class CompleteEventScanner {

    /**
     * The name of the event that ends the results of an operation.
     */
    static final String COMPLETE = "complete";

    private static final byte[] BYTE_ORDER_MARK = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
    private static final byte[] EVENT = "event".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] EVENT_COMPLETE = "event:complete".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] EVENT_SPACE_COMPLETE = "event: complete".getBytes(StandardCharsets.ISO_8859_1);
    private static final byte[] DATA = "data".getBytes(StandardCharsets.ISO_8859_1);

    // a longer line cannot name the event
    private final byte[] line = new byte[BYTE_ORDER_MARK.length + EVENT_SPACE_COMPLETE.length + 1];
    private int length;
    private boolean firstLine = true;
    private boolean afterCarriageReturn;
    // of the event that is being read: whether it is named complete, and whether it has data
    private boolean named;
    private boolean withData;

    /**
     * @param chunk the next bytes of the stream
     * @return the offset in the chunk of what follows the first {@code complete} event without
     * data, or -1 if no such event ends in the chunk
     */
    int scan(byte[] chunk) {
        for (int i = 0; i < chunk.length; i++) {
            byte b = chunk[i];
            // the line feed of a carriage return and line feed, which ended the line already
            boolean endedAlready = afterCarriageReturn && b == '\n';
            afterCarriageReturn = b == '\r';
            if (endedAlready) {
                continue;
            }
            if (b == '\r' || b == '\n') {
                if (endLine()) {
                    return i + 1;
                }
            } else if (length < line.length) {
                line[length++] = b;
            }
        }
        return -1;
    }

    /**
     * @return whether the line is the blank one that ends a {@code complete} event without data
     */
    private boolean endLine() {
        int start = 0;
        int len = length;
        length = 0;
        if (firstLine) {
            firstLine = false;
            if (startsWith(start, len, BYTE_ORDER_MARK)) {
                start += BYTE_ORDER_MARK.length;
            }
        }
        if (start == len) {
            boolean ends = named && !withData;
            named = false;
            withData = false;
            return ends;
        }
        if (startsWith(start, len, EVENT) && (len - start == EVENT.length || line[start + EVENT.length] == ':')) {
            // the last name of an event is its name
            named = equalsBytes(start, len, EVENT_COMPLETE) || equalsBytes(start, len, EVENT_SPACE_COMPLETE);
        } else if (startsWith(start, len, DATA) && (len - start == DATA.length || line[start + DATA.length] == ':')) {
            withData = true;
        }
        return false;
    }

    private boolean startsWith(int start, int end, byte[] prefix) {
        if (end - start < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (line[start + i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private boolean equalsBytes(int start, int end, byte[] expected) {
        return end - start == expected.length && startsWith(start, end, expected);
    }
}
