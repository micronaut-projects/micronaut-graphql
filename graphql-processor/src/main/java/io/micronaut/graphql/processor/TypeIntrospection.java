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
import org.jspecify.annotations.Nullable;

import java.util.Set;

/**
 * What the bean introspection of a type carries. The default property fetcher reads the properties
 * of the type through it, and checks only the access annotations that it carries.
 *
 * @param name     the name of the type
 * @param declared whether the type declares an introspection
 * @param metadata whether it carries annotations
 * @param includes the only properties it carries, or none if it carries every property
 * @param excludes the properties it does not carry
 * @since 6.0.0
 */
record TypeIntrospection(String name, boolean declared, boolean metadata, Set<String> includes, Set<String> excludes) {

    static TypeIntrospection of(ClassElement type) {
        return new TypeIntrospection(type.getName(), type.hasStereotype(JavaTypes.INTROSPECTED),
                type.booleanValue(JavaTypes.INTROSPECTED, "annotationMetadata").orElse(true),
                Set.of(type.stringValues(JavaTypes.INTROSPECTED, "includes")),
                Set.of(type.stringValues(JavaTypes.INTROSPECTED, "excludes")));
    }

    /**
     * @return why the access annotation of the type would not be checked, or {@code null} if it is
     */
    @Nullable String uncheckedAccess() {
        return uncheckedAccess(name, null);
    }

    /**
     * @param what     what the message calls the element with the access annotation
     * @param property the property that is the element, or {@code null} if it is the type
     * @return why the access annotation would not be checked, or {@code null} if it is
     */
    @Nullable String uncheckedAccess(String what, @Nullable String property) {
        if (!declared) {
            return what + " has an access annotation, which is checked only for a type whose properties are read through bean"
                    + " introspection, but " + name + " is not annotated with @Introspected or @Serdeable";
        }
        String reason;
        if (!metadata) {
            reason = "is generated without annotation metadata";
        } else if (property != null && !carries(property)) {
            reason = "does not include the property";
        } else {
            return null;
        }
        return what + " has an access annotation, which cannot be checked, as the introspection of " + name + " "
                + reason + ": the property would be denied to every user. Introspect the type with its annotation metadata and"
                + " the property";
    }

    private boolean carries(String property) {
        return !excludes.contains(property) && (includes.isEmpty() || includes.contains(property));
    }
}
