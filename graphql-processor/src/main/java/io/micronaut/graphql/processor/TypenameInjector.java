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

import graphql.language.Definition;
import graphql.language.Directive;
import graphql.language.Document;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.Node;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.SelectionSetContainer;
import graphql.language.SourceLocation;
import graphql.language.StringValue;
import io.micronaut.graphql.processor.ClientSelectionChecker.Place;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Adds {@code __typename} to selection sets of a GraphQL document. It inserts the field into the
 * text, rather than printing the parsed document again, so that the comments and layout of the
 * document stay, and nothing else of what is sent changes. A fragment whose spreads differ in where
 * they need the field is copied, so that each spread gets only what it needs.
 *
 * @since 6.0.0
 */
final class TypenameInjector {

    /**
     * What is before the name of a fragment, where it is spread or defined.
     */
    private static final Pattern BEFORE_NAME = Pattern.compile("(?:\\.\\.\\.|fragment)(?:[\\s,\\uFEFF]|#[^\\r\\n]*)*");

    private final String text;
    private final Document document;
    private final Set<Place> places;
    private final Map<String, FragmentDefinition> fragments = new LinkedHashMap<>();
    // the ways in which each fragment is read
    private final Map<String, List<Body>> bodies = new LinkedHashMap<>();
    // what makes the name of the copy for each, empty for the one that keeps the name
    private final Map<String, Map<Body, String>> suffixes = new LinkedHashMap<>();

    private TypenameInjector(String text, Document document, Set<Place> places) {
        this.text = text;
        this.document = document;
        this.places = places;
        document.getDefinitionsOfType(FragmentDefinition.class).forEach(fragment -> fragments.put(fragment.getName(), fragment));
    }

    /**
     * @param text      the text of a GraphQL document
     * @param document  the document, whose fragments do not spread themselves
     * @param operation the operation to run
     * @param places    the selection sets of the operation to add the field to
     * @return the document with the field first in each of them
     */
    static String inject(String text, Document document, OperationDefinition operation, Set<Place> places) {
        return new TypenameInjector(text, document, places).inject(operation);
    }

    private String inject(OperationDefinition operation) {
        Body root = body(operation.getSelectionSet(), List.of());
        nameCopies();
        Map<Integer, String> insertions = insertions(root);
        StringBuilder copies = new StringBuilder();
        suffixes.forEach((name, ways) -> ways.forEach((body, suffix) -> {
            if (suffix.isEmpty()) {
                insertions.putAll(insertions(body));
                return;
            }
            FragmentDefinition fragment = fragments.get(name);
            Map<Integer, String> copied = insertions(body);
            copied.put(endOfName(fragment, name), suffix);
            prefixLabels(fragment, name + suffix + ":", copied);
            copies.append('\n').append(insert(copied, offset(fragment), end(fragment)).strip());
        }));
        return insert(insertions, 0, text.length()) + copies;
    }

    private Body body(SelectionSet selectionSet, List<FragmentSpread> spreads) {
        Body body = new Body(new HashSet<>(), new LinkedHashMap<>());
        fill(body, selectionSet, spreads);
        return body;
    }

    private void fill(Body body, SelectionSet selectionSet, List<FragmentSpread> spreads) {
        if (places.contains(new Place(spreads, selectionSet))) {
            body.typenames().add(selectionSet);
        }
        for (Selection<?> selection : selectionSet.getSelections()) {
            if (selection instanceof FragmentSpread spread) {
                Body fragment = body(fragments.get(spread.getName()).getSelectionSet(), ClientSelectionChecker.through(spreads, spread));
                body.spreads().put(spread, fragment);
                List<Body> ways = bodies.computeIfAbsent(spread.getName(), name -> new ArrayList<>());
                if (!ways.contains(fragment)) {
                    // the fragment as it is written keeps its name
                    ways.add(fragment.isChanged() ? ways.size() : 0, fragment);
                }
            } else if (selection instanceof SelectionSetContainer<?> container && container.getSelectionSet() != null) {
                fill(body, container.getSelectionSet(), spreads);
            }
        }
    }

    private void nameCopies() {
        Set<String> names = new HashSet<>(fragments.keySet());
        bodies.forEach((name, ways) -> {
            Map<Body, String> given = new LinkedHashMap<>();
            for (Body body : ways) {
                String suffix = "";
                for (int number = 2; !given.isEmpty() && !names.add(name + suffix); number++) {
                    suffix = "_" + number;
                }
                given.put(body, suffix);
            }
            suffixes.put(name, given);
        });
    }

    /**
     * GraphQL allows a label of {@code @defer} and {@code @stream} only once in a document. No name has a colon, so
     * the labels of two copies differ.
     */
    private void prefixLabels(Node<?> node, String prefix, Map<Integer, String> insertions) {
        if (node instanceof Directive directive && (directive.getName().equals("defer") || directive.getName().equals("stream"))
            && directive.getArgument("label") != null && directive.getArgument("label").getValue() instanceof StringValue label) {
            int start = offset(label);
            insertions.put(start + (text.startsWith("\"\"\"", start) ? 3 : 1), prefix);
        }
        node.getChildren().forEach(child -> prefixLabels(child, prefix, insertions));
    }

    /**
     * @return what to insert into the text of an operation or a fragment, by the index to insert it at
     */
    private Map<Integer, String> insertions(Body body) {
        Map<Integer, String> insertions = new TreeMap<>();
        for (SelectionSet selectionSet : body.typenames()) {
            int start = offset(selectionSet) + 1;
            insertions.put(start, Character.isWhitespace(text.charAt(start)) ? " __typename" : "__typename ");
        }
        body.spreads().forEach((spread, fragment) ->
            insertions.put(endOfName(spread, spread.getName()), suffixes.get(spread.getName()).get(fragment)));
        return insertions;
    }

    private String insert(Map<Integer, String> insertions, int start, int end) {
        StringBuilder result = new StringBuilder();
        int from = start;
        for (Map.Entry<Integer, String> insertion : insertions.entrySet()) {
            result.append(text, from, insertion.getKey()).append(insertion.getValue());
            from = insertion.getKey();
        }
        return result.append(text, from, end).toString();
    }

    private int endOfName(Node<?> node, String name) {
        Matcher matcher = BEFORE_NAME.matcher(text).region(offset(node), text.length());
        matcher.lookingAt();
        return matcher.end() + name.length();
    }

    /**
     * @return where the definition after a fragment begins, or the text ends
     */
    private int end(FragmentDefinition fragment) {
        List<Definition> definitions = document.getDefinitions();
        int next = definitions.indexOf(fragment) + 1;
        return next == definitions.size() ? text.length() : offset(definitions.get(next));
    }

    /**
     * @return the index of a node, whose column counts code points from 1
     */
    private int offset(Node<?> node) {
        SourceLocation location = node.getSourceLocation();
        int start = 0;
        for (int line = 1; line < location.getLine(); line++) {
            start = text.indexOf('\n', start) + 1;
        }
        return text.offsetByCodePoints(start, location.getColumn() - 1);
    }

    /**
     * One way to read the selection set of an operation or a fragment.
     *
     * @param typenames the selection sets in it that need the field
     * @param spreads   how the fragment of each spread in it is read
     */
    private record Body(Set<SelectionSet> typenames, Map<FragmentSpread, Body> spreads) {

        boolean isChanged() {
            return !typenames.isEmpty() || spreads.values().stream().anyMatch(Body::isChanged);
        }
    }
}
