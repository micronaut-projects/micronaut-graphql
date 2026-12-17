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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Parses {@code multipart/mixed} incremental GraphQL responses framed by a MIME boundary.
 *
 * <p>The bytes are buffered until a part is complete, and only then decoded, so a character
 * that spans two network chunks is decoded whole. The size limit applies to each part, however
 * the parts are split into chunks.</p>
 */
final class MultipartMixedParser {

    private static final int WAIT = -1;

    private final byte[] boundaryMarker;
    private final int maxPartSize;
    private byte[] buffer = new byte[256];
    private int length;
    private boolean finished;

    MultipartMixedParser(String boundary, int maxPartSize) {
        this.boundaryMarker = ("--" + boundary).getBytes(StandardCharsets.UTF_8);
        this.maxPartSize = maxPartSize;
    }

    /**
     * Feeds the next chunk of bytes and returns any completed JSON payloads.
     */
    List<String> feed(byte[] chunk) {
        if (finished || chunk.length == 0) {
            return List.of();
        }
        append(chunk);

        List<String> payloads = new ArrayList<>();
        while (true) {
            int firstBoundary = indexOfBoundary(0);
            if (firstBoundary < 0) {
                // nothing but the preamble or the start of a boundary so far
                checkSize(length);
                break;
            }
            int afterMarker = firstBoundary + boundaryMarker.length;
            if (afterMarker + 1 < length && buffer[afterMarker] == '-' && buffer[afterMarker + 1] == '-') {
                length = 0;
                finished = true;
                break;
            }
            int headerStart = skipDelimiterLineEnd(afterMarker);
            if (headerStart == WAIT) {
                // the rest of the boundary line is still to come: its padding is held to the
                // limit, so a line that never ends cannot grow the buffer without bound
                discard(firstBoundary);
                break;
            }
            int nextBoundary = indexOfBoundary(headerStart);
            if (nextBoundary < 0) {
                // keep the part from its boundary on, until the next boundary arrives. The end of
                // the buffer may be the start of that boundary, which the part does not include
                checkSize(length - headerStart - partialMarkerLength(headerStart));
                discard(firstBoundary);
                break;
            }
            checkSize(nextBoundary - headerStart);
            String part = new String(buffer, headerStart, nextBoundary - headerStart, StandardCharsets.UTF_8);
            discard(nextBoundary);
            String body = extractBody(part);
            if (!body.isEmpty()) {
                payloads.add(body);
            }
        }
        return payloads;
    }

    /**
     * @return whether the closing delimiter has been read: a response that ends before it was cut
     * off, and its buffered part is lost
     */
    boolean isFinished() {
        return finished;
    }

    private void checkSize(int partSize) {
        if (partSize > maxPartSize) {
            throw new IllegalStateException("An incremental GraphQL multipart part exceeds " + maxPartSize
                + " bytes, the maximum that graphql.client.max-event-size sets");
        }
    }

    private void append(byte[] chunk) {
        if (length + chunk.length > buffer.length) {
            buffer = Arrays.copyOf(buffer, Math.max(buffer.length * 2, length + chunk.length));
        }
        System.arraycopy(chunk, 0, buffer, length, chunk.length);
        length += chunk.length;
    }

    private void discard(int count) {
        if (count > 0) {
            System.arraycopy(buffer, count, buffer, 0, length - count);
            length -= count;
        }
    }

    private int indexOfBoundary(int fromIndex) {
        int last = length - boundaryMarker.length;
        for (int idx = fromIndex; idx <= last; idx++) {
            if ((idx == 0 || buffer[idx - 1] == '\n' || buffer[idx - 1] == '\r') && startsWithMarker(idx)) {
                return idx;
            }
        }
        return -1;
    }

    private boolean startsWithMarker(int idx) {
        for (int i = 0; i < boundaryMarker.length; i++) {
            if (buffer[idx + i] != boundaryMarker[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return the length of the longest end of the buffer, after the given index, that may be the
     * start of a boundary marker: one that starts a line, and is shorter than the marker
     */
    private int partialMarkerLength(int fromIndex) {
        for (int size = Math.min(boundaryMarker.length - 1, length - fromIndex); size > 0; size--) {
            int idx = length - size;
            if ((buffer[idx - 1] == '\n' || buffer[idx - 1] == '\r')
                    && Arrays.equals(buffer, idx, length, boundaryMarker, 0, size)) {
                return size;
            }
        }
        return 0;
    }

    /**
     * Skips the end of a boundary line: any transport padding, of spaces and tabs, and the line
     * break.
     *
     * @return the index after the line break, or {@link #WAIT} if the line has not ended yet
     * @throws IllegalStateException if the line has anything else after the boundary, or more
     * padding than the limit of a part
     */
    private int skipDelimiterLineEnd(int afterMarker) {
        int pos = afterMarker;
        while (pos < length && (buffer[pos] == ' ' || buffer[pos] == '\t')) {
            pos++;
        }
        // the padding, without the line break, is held to the limit of a part, however the
        // chunks split the line
        checkSize(pos - afterMarker);
        if (pos >= length) {
            return WAIT;
        }
        if (buffer[pos] == '\r') {
            if (pos + 1 >= length) {
                // the line feed may be in the next chunk
                return WAIT;
            }
            return buffer[pos + 1] == '\n' ? pos + 2 : pos + 1;
        }
        if (buffer[pos] == '\n') {
            return pos + 1;
        }
        if (pos == afterMarker && buffer[pos] == '-' && pos + 1 == length) {
            // the first dash of the closing delimiter, whose second is in the next chunk
            return WAIT;
        }
        throw new IllegalStateException("An incremental GraphQL multipart response has a boundary line with more after its"
            + " boundary than transport padding");
    }

    private static String extractBody(String part) {
        int sep = part.indexOf("\r\n\r\n");
        int offset = 4;
        if (sep < 0) {
            sep = part.indexOf("\n\n");
            offset = 2;
        }
        String raw = sep < 0 ? part : part.substring(sep + offset);
        // Strip trailing line break right before the next boundary
        int end = raw.length();
        while (end > 0 && (raw.charAt(end - 1) == '\n' || raw.charAt(end - 1) == '\r')) {
            end--;
        }
        return raw.substring(0, end).trim();
    }
}
