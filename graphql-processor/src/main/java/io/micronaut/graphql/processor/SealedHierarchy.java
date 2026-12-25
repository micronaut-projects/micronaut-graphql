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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The classes that a value of a sealed type can have, found through the sealed types that it
 * permits.
 *
 * @param concrete the concrete classes that the type permits, directly or through others
 * @param open     the interfaces and abstract classes among the permitted subtypes that are not
 *                 sealed, whose implementations are not known
 * @since 6.0.0
 */
record SealedHierarchy(List<ClassElement> concrete, List<ClassElement> open) {

    /**
     * @param type          a sealed type
     * @param belowConcrete whether to go on to the classes that a concrete sealed class permits
     * @return the classes that its values can have, without the type itself
     */
    static SealedHierarchy of(ClassElement type, boolean belowConcrete) {
        Map<String, ClassElement> concrete = new LinkedHashMap<>();
        Map<String, ClassElement> open = new LinkedHashMap<>();
        collect(type, belowConcrete, concrete, open);
        return new SealedHierarchy(new ArrayList<>(concrete.values()), new ArrayList<>(open.values()));
    }

    /**
     * @return whether no class but the {@link #concrete} ones can be the class of a value
     */
    boolean isClosed() {
        return open.isEmpty() && concrete.stream().allMatch(type -> type.isFinal() || type.isSealed() || type.isEnum());
    }

    private static void collect(ClassElement type, boolean belowConcrete, Map<String, ClassElement> concrete, Map<String, ClassElement> open) {
        for (ClassElement subtype : type.getPermittedSubclasses()) {
            boolean isAbstract = JavaTypes.isAbstract(subtype);
            if (!isAbstract) {
                concrete.putIfAbsent(subtype.getName(), subtype);
            } else if (!subtype.isSealed()) {
                open.putIfAbsent(subtype.getName(), subtype);
            }
            // the classes that an enum permits are those of its constants, which are values of the enum
            if (subtype.isSealed() && !subtype.isEnum() && (isAbstract || belowConcrete)) {
                collect(subtype, belowConcrete, concrete, open);
            }
        }
    }
}
