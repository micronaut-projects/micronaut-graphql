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
import java.util.TreeMap;

/**
 * Discovers compile-time scalar mappings from {@link GraphQLScalars}-annotated descriptors on the
 * compile classpath and {@value #RESOURCE_PATH} descriptors on the processor classpath.
 *
 * <p>Mappings from {@link GraphQLScalars} are loaded first (that of {@code micronaut-graphql-scalars},
 * then the others sorted by class name), followed by
 * {@value #RESOURCE_PATH} entries (sorted by URL), so resource descriptors override compile-time
 * class descriptors.</p>
 */
final class ScalarDescriptors {

    static final String RESOURCE_PATH = "META-INF/micronaut/graphql/scalars.properties";

    /**
     * The descriptor of the {@code micronaut-graphql-scalars} module, which gives way to every
     * other one, so that adding the module renames no scalar.
     */
    private static final String EXTENDED_SCALARS_DESCRIPTOR = "io.micronaut.graphql.scalars.ExtendedScalarsDescriptor";

    private ScalarDescriptors() {
    }

    /**
     * Loads scalar mappings from compile-classpath {@link GraphQLScalars} descriptors and
     * processor-classpath {@value #RESOURCE_PATH} resources.
     *
     * @param context  the visitor context for reporting malformed entries
     * @param fallback the element on which to report errors
     * @return the discovered Java-type-to-GraphQL-scalar mappings
     */
    static Map<String, String> load(VisitorContext context, Element fallback) {
        Map<String, String> scalars = new LinkedHashMap<>();
        loadAnnotations(context, scalars);
        Map<String, URL> urls = new TreeMap<>();
        collect(ScalarDescriptors.class.getClassLoader(), urls, context, fallback);
        ClassLoader contextLoader = Thread.currentThread().getContextClassLoader();
        if (contextLoader != null && contextLoader != ScalarDescriptors.class.getClassLoader()) {
            collect(contextLoader, urls, context, fallback);
        }
        loadResources(urls, scalars, context, fallback);
        return scalars.isEmpty() ? Map.of() : Map.copyOf(scalars);
    }

    static void loadAnnotations(VisitorContext context, Map<String, String> target) {
        List<ClassElement> descriptors = new ArrayList<>(
                List.of(context.getClassElements(GraphQLScalars.PACKAGE, GraphQLScalars.class.getName())));
        descriptors.sort(Comparator.comparing((ClassElement descriptor) -> !descriptor.getName().equals(EXTENDED_SCALARS_DESCRIPTOR))
                .thenComparing(ClassElement::getName));
        for (ClassElement descriptor : descriptors) {
            String[] entries = descriptor.stringValues(GraphQLScalars.class);
            for (int i = 0; i < entries.length; i++) {
                parseEntry(entries[i], descriptor.getName() + " entry " + (i + 1), target, context, descriptor);
            }
        }
    }

    static void loadResources(Map<String, URL> urls, Map<String, String> target,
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

    static void parse(BufferedReader reader, String location, Map<String, String> target,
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

    private static void parseEntry(String raw, String where, Map<String, String> target,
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
        target.put(javaType, scalarName);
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
}
