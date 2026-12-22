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

import graphql.language.Node;
import io.micronaut.inject.ast.Element;

/**
 * Where a Java type is used for a type of the schema: a field, an argument or an input field, or
 * an element of the list that one is.
 *
 * @param at         the Java element whose type is checked, which a mismatch is reported on
 * @param definition the SDL definition of the field, argument or input field, for messages
 * @param what       what messages call it, such as {@code The field Query.book}
 * @param nested     whether the type is that of the elements of a list
 * @since 6.0.0
 */
record Usage(Element at, Node<?> definition, String what, boolean nested) {

    /**
     * @param at         the Java element whose type is checked
     * @param definition the SDL definition
     * @param what       what messages call it
     */
    Usage(Element at, Node<?> definition, String what) {
        this(at, definition, what, false);
    }

    /**
     * @return the use of the type of the list's elements
     */
    Usage element() {
        return new Usage(at, definition, what + " element", true);
    }
}
