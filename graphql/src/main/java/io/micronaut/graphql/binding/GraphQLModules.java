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
package io.micronaut.graphql.binding;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.graphql.annotation.GraphQLModule;
import org.jspecify.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * The modules compiled with the GraphQL annotation processor, as their indexes describe them. Each
 * module has a service entry of {@link GraphQLModule} that names the class the processor
 * generated for it, and its resources in a directory of its own, so that no two modules write the
 * same resource, which would hide one of them in an application packaged as a single jar.
 *
 * <p>A module compiled with this version of the processor also has a generated class,
 * {@link GeneratedGraphQLModule}, which describes it in place of its index, and holds the
 * definitions of its SDL files and its resolver methods.</p>
 *
 * @param id         the module's id
 * @param files      the SDL files the module was compiled with
 * @param enumValues the enum values its Java enums bind, as {@code Enum.VALUE=CONSTANT}
 * @param generated  the generated class of the module, or {@code null} for a module that has only
 *                   its index
 * @since 6.0.0
 */
@Internal
record GraphQLModules(String id, List<SchemaFile> files, List<String> enumValues, @Nullable GeneratedGraphQLModule generated) {

    private static final String FILE = "file ";
    private static final String ENUM = "enum ";

    /**
     * @return the classpath directory of the module's resources
     */
    String resources() {
        return GraphQLModule.RESOURCES + id + "/";
    }

    /**
     * @param file an SDL file of the module
     * @return the classpath path of the copy of the file that the module was compiled with
     */
    String copy(SchemaFile file) {
        return resources() + "files/" + file.sha256() + ".graphqls";
    }

    /**
     * @param classLoader the class loader
     * @return the modules on the classpath, ordered by id
     */
    static List<GraphQLModules> load(ClassLoader classLoader) {
        List<String> classes = new ArrayList<>();
        SoftServiceLoader.newCollector(GraphQLModule.class.getName(), line -> true, classLoader, name -> name).collect(classes, false);
        Map<String, GeneratedGraphQLModule> generated = new HashMap<>();
        for (GeneratedGraphQLModule module : SoftServiceLoader.load(GeneratedGraphQLModule.class, classLoader).disableFork().collectAll()) {
            generated.putIfAbsent(module.id(), module);
        }
        List<GraphQLModules> modules = new ArrayList<>();
        for (String className : new TreeSet<>(classes)) {
            String simpleName = className.substring(className.lastIndexOf('.') + 1);
            if (!simpleName.startsWith(GraphQLModule.CLASS_PREFIX)) {
                continue;
            }
            String id = simpleName.substring(GraphQLModule.CLASS_PREFIX.length());
            GeneratedGraphQLModule module = generated.get(id);
            if (module != null) {
                String[] paths = module.files();
                String[] hashes = module.hashes();
                List<SchemaFile> files = new ArrayList<>(paths.length);
                for (int i = 0; i < paths.length; i++) {
                    files.add(new SchemaFile(paths[i], hashes[i]));
                }
                modules.add(new GraphQLModules(id, files, List.of(module.enumValues()), module));
                continue;
            }
            String index = GraphQLModule.RESOURCES + id + "/index";
            URL url = classLoader.getResource(index);
            if (url == null) {
                continue;
            }
            List<SchemaFile> files = new ArrayList<>();
            List<String> enumValues = new ArrayList<>();
            for (String line : lines(url)) {
                int hash = line.lastIndexOf(' ');
                if (line.startsWith(FILE) && hash > FILE.length()) {
                    files.add(new SchemaFile(line.substring(FILE.length(), hash), line.substring(hash + 1)));
                } else if (line.startsWith(ENUM)) {
                    enumValues.add(line.substring(ENUM.length()));
                }
            }
            modules.add(new GraphQLModules(id, files, enumValues, null));
        }
        return modules;
    }

    private static List<String> lines(URL url) {
        List<String> lines = new ArrayList<>();
        try (InputStream stream = url.openStream();
             BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            reader.lines()
                    .map(String::trim)
                    .filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .forEach(lines::add);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + url, e);
        }
        return lines;
    }

    /**
     * An SDL file a module was compiled with.
     *
     * @param path   the classpath path of the file
     * @param sha256 the hex SHA-256 digest of its content
     */
    record SchemaFile(String path, String sha256) {
    }
}
