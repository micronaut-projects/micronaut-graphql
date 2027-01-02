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

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The types that {@code @SerdeImport} imports, and the types the clients need imported. A client
 * may come before the class that imports its types, so the types it needs are checked once every
 * class has been visited.
 *
 * @since 6.0.0
 */
@Internal
final class SerdeImports {

    private final Set<String> imported = new HashSet<>();
    private final List<Requirement> required = new ArrayList<>();

    void add(String type) {
        imported.add(type);
    }

    /**
     * @param type    the name of a type that is not annotated for Micronaut Serialization
     * @param message the failure if no {@code @SerdeImport} imports it
     * @param method  the method of the client that needs it
     */
    void require(String type, String message, MethodElement method) {
        required.add(new Requirement(type, message, method));
    }

    /**
     * Fails the methods whose types no {@code @SerdeImport} imports.
     *
     * @param context the context
     */
    void check(VisitorContext context) {
        for (Requirement requirement : required) {
            if (!imported.contains(requirement.type())) {
                context.fail(requirement.message(), requirement.method());
            }
        }
        required.clear();
    }

    private record Requirement(String type, String message, MethodElement method) {
    }
}
