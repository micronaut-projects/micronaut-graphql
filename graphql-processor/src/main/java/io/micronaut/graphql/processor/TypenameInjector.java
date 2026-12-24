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

import graphql.language.SourceLocation;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * Adds {@code __typename} to selection sets of a GraphQL document. It inserts the field into the
 * text, rather than printing the parsed document again, so that the comments and layout of the
 * document stay, and nothing else of what is sent changes.
 *
 * @since 6.0.0
 */
final class TypenameInjector {

    private TypenameInjector() {
    }

    /**
     * @param document      the text of a GraphQL document
     * @param selectionSets where the selection sets to add the field to begin, as the parser gives it
     * @return the document with the field first in each of them
     */
    static String inject(String document, Collection<SourceLocation> selectionSets) {
        StringBuilder text = new StringBuilder(document);
        // from the end, so that an insertion does not move the places before it
        List<SourceLocation> ordered = selectionSets.stream()
            .sorted(Comparator.comparingInt(SourceLocation::getLine).thenComparingInt(SourceLocation::getColumn).reversed())
            .toList();
        for (SourceLocation location : ordered) {
            int brace = offset(document, location);
            boolean spaced = Character.isWhitespace(document.charAt(brace + 1));
            text.insert(brace + 1, spaced ? " __typename" : "__typename ");
        }
        return text.toString();
    }

    /**
     * @return the index of a location, whose column counts code points from 1
     */
    private static int offset(String document, SourceLocation location) {
        int start = 0;
        for (int line = 1; line < location.getLine(); line++) {
            start = document.indexOf('\n', start) + 1;
        }
        return document.offsetByCodePoints(start, location.getColumn() - 1);
    }
}
