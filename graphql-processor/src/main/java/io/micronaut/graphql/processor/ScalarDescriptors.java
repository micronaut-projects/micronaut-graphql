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

/**
 * Discovers compile-time scalar mappings from {@link GraphQLScalars}-annotated descriptors on the
 * compile classpath and {@value #RESOURCE_PATH} descriptors on the processor classpath.
 *
 * <p>Mappings from {@link GraphQLScalars} are loaded first (sorted by class name), followed by
 * {@value #RESOURCE_PATH} entries (sorted by URL), so resource descriptors override compile-time
 * class descriptors.</p>
 *
 * <p>Two descriptors of the same kind that map one Java type to different scalars are a conflict,
 * unless the {@code micronaut.graphql.schema.scalars} option maps the type. {@link ScalarTypes}
 * fails the build for a conflict if the type is used.</p>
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
        Mappings annotations = new Mappings();
        loadAnnotations(context, annotations);
        Map<String, URL> urls = new TreeMap<>();
        collect(ScalarDescriptors.class.getClassLoader(), urls, context, fallback);
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null && contextLoader != ScalarDescriptors.class.getClassLoader()) {
            collect(contextLoader, urls, context, fallback);
        }
        Mappings resources = new Mappings();
        loadResources(urls, resources, context, fallback);
        // a resource overrides the annotations, and so settles what they disagree on
        annotations.conflicts.keySet().removeAll(resources.scalars.keySet());
        Map<String, String> conflicts = new TreeMap<>(annotations.conflicts);
        conflicts.putAll(resources.conflicts);
        conflicts.keySet().removeAll(chosen);
        Map<String, String> scalars = new LinkedHashMap<>();
        annotations.scalars.forEach((type, mapping) -> scalars.put(type, mapping.scalar()));
        resources.scalars.forEach((type, mapping) -> scalars.put(type, mapping.scalar()));
        return new Discovered(Map.copyOf(scalars), Map.copyOf(conflicts));
    }

    private static void loadAnnotations(VisitorContext context, Mappings target) {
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

    private static void loadResources(Map<String, URL> urls, Mappings target,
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

    private static void parse(BufferedReader reader, String location, Mappings target,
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

    private static void parseEntry(String raw, String where, Mappings target,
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
        target.add(javaType, scalarName, where);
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
     * @param conflicts the Java types that descriptors disagree on, with the error
     */
    record Discovered(Map<String, String> scalars, Map<String, String> conflicts) {
    }

    private record Mapping(String scalar, String source) {
    }

    /**
     * The mappings of one kind of descriptor, and the types they disagree on, with the error.
     */
    private static final class Mappings {
        private final Map<String, Mapping> scalars = new LinkedHashMap<>();
        private final Map<String, String> conflicts = new LinkedHashMap<>();

        private void add(String javaType, String scalar, String source) {
            Mapping previous = scalars.put(javaType, new Mapping(scalar, source));
            if (previous != null && !previous.scalar().equals(scalar)) {
                conflicts.put(javaType, "Conflicting GraphQL scalar mappings of " + javaType + ": '" + previous.scalar() + "' in "
                        + previous.source() + " and '" + scalar + "' in " + source + ". Choose one with the annotation processor option "
                        + GraphQLApiVisitor.SCALARS_OPTION + ", such as " + javaType + "=" + scalar);
            }
        }
    }
}
