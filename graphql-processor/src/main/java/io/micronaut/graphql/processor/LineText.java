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
package io.micronaut.graphql.processor;

import java.util.HexFormat;

/**
 * Writes the values and the names of the sources into a line of text, so that they cannot end the
 * line, and two that differ are not written the same.
 *
 * @since 6.0.0
 */
final class LineText {

    private LineText() {
    }

    /**
     * @param value a value, such as one of an annotation
     * @return the value in quotes, with the escapes of a Java string for a quote, a backslash and
     * each character that is not visible, other than a space
     */
    static String quote(String value) {
        StringBuilder quoted = new StringBuilder(value.length() + 2).append('"');
        value.codePoints().forEach(character -> {
            switch (character) {
                case '"', '\\' -> quoted.append('\\').append((char) character);
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                case '\t' -> quoted.append("\\t");
                default -> {
                    if (character == ' ' || isVisible(character)) {
                        quoted.appendCodePoint(character);
                    } else {
                        for (char unit : Character.toChars(character)) {
                            quoted.append("\\u").append(HexFormat.of().toHexDigits(unit));
                        }
                    }
                }
            }
        });
        return quoted.append('"').toString();
    }

    /**
     * @param name the name of a class, which can be an array, or of a method
     * @return the name, in quotes if it has a character that no name in Java has, as one in Kotlin or
     * Groovy can, or one that is not visible
     */
    static String name(String name) {
        boolean plain = name.codePoints().allMatch(character -> character == '.' || character == '[' || character == ']'
                || Character.isJavaIdentifierPart(character) && isVisible(character));
        return plain ? name : quote(name);
    }

    private static boolean isVisible(int character) {
        return switch (Character.getType(character)) {
            // a half of a surrogate pair has no UTF-8 form, and would become a question mark
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.LINE_SEPARATOR,
                 Character.PARAGRAPH_SEPARATOR, Character.SPACE_SEPARATOR -> false;
            default -> true;
        };
    }
}
