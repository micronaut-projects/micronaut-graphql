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

import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Reads the Java type that a scalar is mapped to: a name or a primitive type, with type arguments,
 * wildcards and array dimensions. The type gets into the generated sources, so that nothing else
 * may be in it.
 *
 * @since 6.0.0
 */
final class JavaTypeSyntax {

    /**
     * The classes of {@code java.lang} that a type may name without their package.
     */
    private static final Set<String> LANG_TYPES = Set.of("String", "Integer", "Double", "Boolean", "Object");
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
        return parse(text) != null;
    }

    /**
     * @param name the name of a Java type
     * @return the name, with its package if it is one of the classes of {@code java.lang} that need none
     */
    static String qualify(String name) {
        return LANG_TYPES.contains(name) ? "java.lang." + name : name;
    }

    /**
     * @param text a text
     * @return the Java type that it is, or {@code null} if it is none: the same for each way to write the type
     */
    static @Nullable TypeDef parse(String text) {
        JavaTypeSyntax syntax = new JavaTypeSyntax(text.strip());
        TypeDef type = syntax.type();
        return syntax.position == syntax.text.length() ? type : null;
    }

    private @Nullable TypeDef type() {
        skipSpaces();
        int start = position;
        while (position < text.length() && (Character.isJavaIdentifierPart(text.charAt(position)) || text.charAt(position) == '.')) {
            position++;
        }
        String name = text.substring(start, position);
        if (PRIMITIVES.contains(name)) {
            return array(TypeDef.primitive(name));
        }
        if (!SourceVersion.isName(name)) {
            return null;
        }
        ClassTypeDef type = ClassTypeDef.of(qualify(name));
        if (!accept("<")) {
            return array(type);
        }
        List<TypeDef> arguments = new ArrayList<>();
        do {
            TypeDef argument = typeArgument();
            if (argument == null) {
                return null;
            }
            arguments.add(argument);
        } while (accept(","));
        return accept(">") ? array(TypeDef.parameterized(type, arguments)) : null;
    }

    private @Nullable TypeDef typeArgument() {
        if (!accept("?")) {
            return referenceType();
        }
        if (accept("extends ")) {
            TypeDef bound = referenceType();
            return bound == null ? null : TypeDef.wildcardSubtypeOf(bound);
        }
        if (accept("super ")) {
            TypeDef bound = referenceType();
            return bound == null ? null : TypeDef.wildcardSupertypeOf(bound);
        }
        return TypeDef.wildcard();
    }

    private @Nullable TypeDef referenceType() {
        TypeDef type = type();
        return type instanceof TypeDef.Primitive ? null : type;
    }

    /**
     * @return the type with the array dimensions that follow it, or {@code null} if one is not closed
     */
    private @Nullable TypeDef array(TypeDef type) {
        int dimensions = 0;
        while (accept("[")) {
            if (!accept("]")) {
                return null;
            }
            dimensions++;
        }
        return dimensions == 0 ? type : TypeDef.array(type, dimensions);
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
