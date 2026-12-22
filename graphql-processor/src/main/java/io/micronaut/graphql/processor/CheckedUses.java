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

import io.micronaut.inject.ast.ClassElement;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The uses of classes for types of the schema that were checked. The type arguments of a class can
 * differ between two uses, which are then checked apart.
 *
 * @since 6.0.0
 */
final class CheckedUses {

    /**
     * How many uses of a class with different type arguments are checked for a type of the schema.
     * A class with a property such as {@code Node<List<T>>} in {@code Node<T>} has no end of them.
     */
    private static final int MAX_USES = 16;

    /**
     * The uses of each class for a type, by the name of the type and that of the class.
     */
    private final Map<String, Set<String>> uses = new HashMap<>();

    /**
     * @param typeName a type of the schema
     * @param type     a class that is used for it
     * @return whether the use is still to be checked
     */
    boolean add(String typeName, ClassElement type) {
        Set<String> checked = uses.computeIfAbsent(typeName + "|" + type.getName(), use -> new HashSet<>());
        return checked.size() < MAX_USES && checked.add(JavaTypes.describe(type));
    }

    /**
     * @return a copy with the uses checked so far, for checks that may be undone
     */
    CheckedUses copy() {
        CheckedUses copy = new CheckedUses();
        uses.forEach((use, checked) -> copy.uses.put(use, new HashSet<>(checked)));
        return copy;
    }
}
