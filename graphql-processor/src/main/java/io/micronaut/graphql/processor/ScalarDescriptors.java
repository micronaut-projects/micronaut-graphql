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

import io.micronaut.graphql.annotation.GraphQLScalars;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Discovers compile-time scalar mappings from {@link GraphQLScalars}-annotated descriptors on the
 * compile classpath and {@value #RESOURCE_PATH} descriptors on the processor classpath.
 *
 * <p>Mappings from {@link GraphQLScalars} are loaded first (sorted by class name), followed by
 * {@value #RESOURCE_PATH} entries (sorted by URL), so resource descriptors override compile-time
 * class descriptors.</p>
 *
 * <p>Two descriptors of the same kind that map one Java type to different scalars are a conflict,
 * unless the {@code micronaut.graphql.schema.scalars} option maps the type. {@link SchemaGenerator}
 * fails the build for a conflict if the schema needs the scalar of the type from them.</p>
 */
final class ScalarDescriptors {

    static final String RESOURCE_PATH = "META-INF/micronaut/graphql/scalars.properties";

    private ScalarDescriptors() {
    }

    /**
     * Loads scalar mappings from compile-classpath {@link GraphQLScalars} descriptors and
     * processor-classpath {@value #RESOURCE_PATH} resources.
     *
     * @param context  the visitor context for reporting malformed entries
     * @param fallback the element on which to report errors
     * @param chosen   the Java types that the build option maps, whose descriptors may disagree
     * @return the discovered Java-type-to-GraphQL-scalar mappings and their conflicts
     */
    static Discovered load(VisitorContext context, Element fallback, Set<String> chosen) {
        Map<String, List<Mapping>> mappings = new LinkedHashMap<>();
        loadAnnotations(context, mappings);
        Map<String, URL> urls = new TreeMap<>();
        collect(ScalarDescriptors.class.getClassLoader(), urls, context, fallback);
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null && contextLoader != ScalarDescriptors.class.getClassLoader()) {
            collect(contextLoader, urls, context, fallback);
        }
        Map<String, List<Mapping>> resources = new LinkedHashMap<>();
        loadResources(urls, resources, context, fallback);
        // a resource overrides the annotations, and so settles what they disagree on
        mappings.putAll(resources);
        Map<String, String> scalars = new LinkedHashMap<>();
        Map<String, Conflict> conflicts = new LinkedHashMap<>();
        mappings.forEach((type, found) -> {
            scalars.put(type, found.getLast().scalar());
            Conflict conflict = chosen.contains(type) ? null : conflict(type, found);
            if (conflict != null) {
                conflicts.put(type, conflict);
            }
        });
        return new Discovered(Map.copyOf(scalars), Map.copyOf(conflicts));
    }

    private static @Nullable Conflict conflict(String javaType, List<Mapping> mappings) {
        // the first source of each scalar
        Map<String, String> sources = new LinkedHashMap<>();
        mappings.forEach(mapping -> sources.putIfAbsent(mapping.scalar(), mapping.source()));
        if (sources.size() == 1) {
            return null;
        }
        String named = sources.entrySet().stream().map(e -> "'" + e.getKey() + "' in " + e.getValue()).collect(Collectors.joining(" and "));
        return new Conflict(Set.copyOf(sources.keySet()), "Conflicting GraphQL scalar mappings of " + javaType + ": " + named
                + ". Choose one with the annotation processor option " + GraphQLApiVisitor.SCALARS_OPTION + ", such as "
                + javaType + "=" + mappings.getLast().scalar());
    }

    private static void loadAnnotations(VisitorContext context, Map<String, List<Mapping>> target) {
        List<ClassElement> descriptors = new ArrayList<>(
                List.of(context.getClassElements(GraphQLScalars.PACKAGE, GraphQLScalars.class.getName())));
        descriptors.sort(Comparator.comparing(ClassElement::getName));
        for (ClassElement descriptor : descriptors) {
            String[] entries = descriptor.stringValues(GraphQLScalars.class);
            for (int i = 0; i < entries.length; i++) {
                parseEntry(entries[i], descriptor.getName() + " entry " + (i + 1), target, context, descriptor);
            }
        }
    }

    private static void loadResources(Map<String, URL> urls, Map<String, List<Mapping>> target,
                                      VisitorContext context, Element fallback) {
        for (Map.Entry<String, URL> entry : urls.entrySet()) {
            String location = entry.getKey();
            URL url = entry.getValue();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
                parse(reader, location, target, context, fallback);
            } catch (IOException e) {
                context.fail("Unable to read GraphQL scalar descriptor " + location + ": " + e.getMessage(), fallback);
            }
        }
    }

    private static void parse(BufferedReader reader, String location, Map<String, List<Mapping>> target,
                              VisitorContext context, Element fallback) throws IOException {
        String line;
        int lineNumber = 0;
        while ((line = reader.readLine()) != null) {
            lineNumber++;
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                continue;
            }
            parseEntry(trimmed, location + " at line " + lineNumber, target, context, fallback);
        }
    }

    private static void parseEntry(String raw, String where, Map<String, List<Mapping>> target,
                                   VisitorContext context, Element element) {
        String trimmed = raw.strip();
        int equals = trimmed.indexOf('=');
        if (equals <= 0 || equals == trimmed.length() - 1) {
            context.fail("Invalid entry in " + where + ": '" + trimmed
                    + "'. Expected fully.qualified.Type=ScalarName", element);
            return;
        }
        String javaType = trimmed.substring(0, equals).strip();
        String scalarName = trimmed.substring(equals + 1).strip();
        if (javaType.isEmpty() || scalarName.isEmpty()) {
            context.fail("Invalid entry in " + where + ": '" + trimmed
                    + "'. Expected fully.qualified.Type=ScalarName", element);
            return;
        }
        target.computeIfAbsent(javaType, type -> new ArrayList<>()).add(new Mapping(scalarName, where));
    }

    private static void collect(@Nullable ClassLoader classLoader, Map<String, URL> urls,
                                VisitorContext context, Element fallback) {
        if (classLoader == null) {
            return;
        }
        try {
            Enumeration<URL> resources = classLoader.getResources(RESOURCE_PATH);
            while (resources.hasMoreElements()) {
                URL url = resources.nextElement();
                urls.putIfAbsent(url.toExternalForm(), url);
            }
        } catch (IOException e) {
            context.fail("Unable to scan classpath for " + RESOURCE_PATH + ": " + e.getMessage(), fallback);
        }
    }

    /**
     * @param scalars   the Java-type-to-GraphQL-scalar mappings
     * @param conflicts what descriptors disagree on, by Java type
     */
    record Discovered(Map<String, String> scalars, Map<String, Conflict> conflicts) {
    }

    /**
     * @param scalars the scalars that descriptors map one Java type to
     * @param message the error, for a schema that needs one of them
     */
    record Conflict(Set<String> scalars, String message) {
    }

    private record Mapping(String scalar, String source) {
    }
}
