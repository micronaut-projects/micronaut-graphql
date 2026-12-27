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
package io.micronaut.graphql.generator.client;

import javax.lang.model.SourceVersion;
import java.util.Set;

/**
 * Reads the Java type that a scalar is mapped to: a name or a primitive type, with type arguments,
 * wildcards and array dimensions. The generator writes the type into the sources as it is, so that
 * nothing else may be in it.
 *
 * @since 6.0.0
 */
final class JavaTypeSyntax {

    private static final Set<String> PRIMITIVES = Set.of("boolean", "byte", "short", "char", "int", "long", "float", "double");

    private final String text;
    private int position;

    private JavaTypeSyntax(String text) {
        this.text = text;
    }

    /**
     * @param text a text
     * @return whether it is a Java type
     */
    static boolean isType(String text) {
        JavaTypeSyntax syntax = new JavaTypeSyntax(text.strip());
        return syntax.type() && syntax.position == syntax.text.length();
    }

    private boolean type() {
        skipSpaces();
        int start = position;
        while (position < text.length() && (Character.isJavaIdentifierPart(text.charAt(position)) || text.charAt(position) == '.')) {
            position++;
        }
        String name = text.substring(start, position);
        return (PRIMITIVES.contains(name) || SourceVersion.isName(name)) && typeArguments() && dimensions();
    }

    private boolean typeArguments() {
        if (!accept("<")) {
            return true;
        }
        do {
            if (!typeArgument()) {
                return false;
            }
        } while (accept(","));
        return accept(">");
    }

    private boolean typeArgument() {
        if (accept("?")) {
            return !accept("extends ") && !accept("super ") || type();
        }
        return type();
    }

    private boolean dimensions() {
        while (accept("[")) {
            if (!accept("]")) {
                return false;
            }
        }
        return true;
    }

    /**
     * @return whether the token was next, after spaces, and has been read
     */
    private boolean accept(String token) {
        skipSpaces();
        if (!text.startsWith(token, position)) {
            return false;
        }
        position += token.length();
        return true;
    }

    private void skipSpaces() {
        while (position < text.length() && text.charAt(position) == ' ') {
            position++;
        }
    }
}
