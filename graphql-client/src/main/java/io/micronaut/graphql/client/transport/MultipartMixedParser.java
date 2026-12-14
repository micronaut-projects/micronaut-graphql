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
import java.util.List;

/**
 * Parses {@code multipart/mixed} incremental GraphQL responses framed by a MIME boundary.
 */
final class MultipartMixedParser {

    private final String boundaryMarker;
    private final String closingMarker;
    private final int maxPartSize;
    private final StringBuilder buffer = new StringBuilder();
    private boolean finished;

    MultipartMixedParser(String boundary, int maxPartSize) {
        this.boundaryMarker = "--" + boundary;
        this.closingMarker = this.boundaryMarker + "--";
        this.maxPartSize = maxPartSize;
    }

    /**
     * Feeds the next chunk of bytes and returns any completed JSON payloads.
     */
    List<String> feed(byte[] chunk) {
        if (finished || chunk.length == 0) {
            return List.of();
        }
        String decoded = new String(chunk, StandardCharsets.UTF_8);
        if (buffer.length() + decoded.length() > maxPartSize) {
            throw new IllegalStateException("An incremental GraphQL multipart chunk exceeds " + maxPartSize
                + " bytes, the maximum that graphql.client.max-event-size sets");
        }
        buffer.append(decoded);

        List<String> payloads = new ArrayList<>();
        while (true) {
            int firstBoundary = indexOfBoundary(0);
            if (firstBoundary < 0) {
                break;
            }
            if (buffer.indexOf(closingMarker, firstBoundary) == firstBoundary) {
                buffer.setLength(0);
                finished = true;
                break;
            }
            int headerStart = skipLineBreak(firstBoundary + boundaryMarker.length());
            if (headerStart < 0) {
                break;
            }
            int nextBoundary = indexOfBoundary(headerStart);
            if (nextBoundary < 0) {
                // Keep buffer from the current boundary onward until the next boundary arrives
                if (firstBoundary > 0) {
                    buffer.delete(0, firstBoundary);
                }
                break;
            }
            String part = buffer.substring(headerStart, nextBoundary);
            buffer.delete(0, nextBoundary);
            String body = extractBody(part);
            if (!body.isEmpty()) {
                payloads.add(body);
            }
        }
        return payloads;
    }

    private int indexOfBoundary(int fromIndex) {
        int pos = fromIndex;
        while (pos < buffer.length()) {
            int idx = buffer.indexOf(boundaryMarker, pos);
            if (idx < 0) {
                return -1;
            }
            if (idx == 0 || buffer.charAt(idx - 1) == '\n' || buffer.charAt(idx - 1) == '\r') {
                return idx;
            }
            pos = idx + boundaryMarker.length();
        }
        return -1;
    }

    private int skipLineBreak(int pos) {
        if (pos >= buffer.length()) {
            return -1;
        }
        if (buffer.charAt(pos) == '\r') {
            return pos + 1 < buffer.length() && buffer.charAt(pos + 1) == '\n' ? pos + 2 : pos + 1;
        }
        if (buffer.charAt(pos) == '\n') {
            return pos + 1;
        }
        return -1;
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
