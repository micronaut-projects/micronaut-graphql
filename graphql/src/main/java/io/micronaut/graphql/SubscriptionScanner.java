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

/**
 * Tells, without parsing it, whether a document can have a subscription: whether the keyword, which
 * cannot be escaped, stands outside every selection set, string and comment. A field, an argument
 * or a comment named so does not make a document one to parse.
 *
 * @since 6.0.0
 */
@Internal
final class SubscriptionScanner {

    private static final String KEYWORD = "subscription";
    private static final String BLOCK_QUOTE = "\"\"\"";
    private static final String ESCAPED_BLOCK_QUOTE = "\\" + BLOCK_QUOTE;

    private final String document;
    private int position;
    private int depth;

    private SubscriptionScanner(String document) {
        this.document = document;
    }

    /**
     * @param document a document, which may be invalid
     * @return whether it can have a subscription
     */
    static boolean mayHaveSubscription(String document) {
        return document.contains(KEYWORD) && new SubscriptionScanner(document).scan();
    }

    private boolean scan() {
        while (position < document.length()) {
            char c = document.charAt(position);
            if (isName(c)) {
                int start = position;
                skipName();
                if (depth == 0 && position - start == KEYWORD.length() && document.startsWith(KEYWORD, start)) {
                    return true;
                }
            } else {
                skip(c);
            }
        }
        return false;
    }

    private void skip(char c) {
        switch (c) {
            case '#' -> skipComment();
            case '"' -> {
                if (document.startsWith(BLOCK_QUOTE, position)) {
                    skipBlockString();
                } else {
                    skipString();
                }
            }
            case '{' -> {
                depth++;
                position++;
            }
            case '}' -> {
                depth = Math.max(0, depth - 1);
                position++;
            }
            default -> position++;
        }
    }

    private void skipName() {
        while (position < document.length() && isName(document.charAt(position))) {
            position++;
        }
    }

    private void skipComment() {
        while (position < document.length() && !isLineEnd(document.charAt(position))) {
            position++;
        }
    }

    /**
     * Skips a string, which a line that ends before it does makes invalid.
     */
    private void skipString() {
        position++;
        while (position < document.length()) {
            char c = document.charAt(position++);
            if (c == '\\') {
                position++;
            } else if (c == '"' || isLineEnd(c)) {
                return;
            }
        }
    }

    /**
     * Skips a block string, in which a backslash escapes only the quotes that would end it.
     */
    private void skipBlockString() {
        position += BLOCK_QUOTE.length();
        while (position < document.length()) {
            if (document.startsWith(BLOCK_QUOTE, position)) {
                position += BLOCK_QUOTE.length();
                return;
            }
            position += document.startsWith(ESCAPED_BLOCK_QUOTE, position) ? ESCAPED_BLOCK_QUOTE.length() : 1;
        }
    }

    private static boolean isName(char c) {
        return c == '_' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9';
    }

    /**
     * @return whether the character ends a line for the parser of GraphQL Java, which ends a comment
     */
    private static boolean isLineEnd(char c) {
        return c == '\n' || c == '\r' || c == '\u2028' || c == '\u2029';
    }
}
