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
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The modules compiled with the GraphQL annotation processor. The processor generates a class for
 * each module, {@link GeneratedGraphQLModule}, registered as a service, which holds the
 * definitions of the module's SDL files, the digests of the files, the enum values its Java enums
 * bind, the properties that the fields of its types bind and its resolver methods. The runtime
 * reads no resource of a module.
 *
 * @param id         the module's id
 * @param files      the SDL files the module was compiled with
 * @param enumValues the enum values its Java enums bind, as {@code Enum.VALUE=CONSTANT}
 * @param fieldProperties the property that each field of an object type that no resolver method
 *                   resolves is read from, as {@code class#field=property}
 * @param inputProperties the constructor parameter or property that each field of an input type
 *                   sets, as {@code inputType|class#field=property}
 * @param generated  the generated class of the module
 * @param root       the classpath path of the module's schema directory, which has no SDL files if the
 *                   module is code-first for that, or null if it reads none
 * @since 6.0.0
 */
@Internal
record GraphQLModules(String id, List<SchemaFile> files, List<String> enumValues, List<String> fieldProperties,
                      List<String> inputProperties, GeneratedGraphQLModule generated, @Nullable String root) {

    /**
     * @param module the generated class of a module
     * @return the module it describes
     */
    static GraphQLModules of(GeneratedGraphQLModule module) {
        String[] paths = module.files();
        String[] hashes = module.hashes();
        List<SchemaFile> files = new ArrayList<>(paths.length);
        for (int i = 0; i < paths.length; i++) {
            files.add(new SchemaFile(paths[i], hashes[i]));
        }
        return new GraphQLModules(module.id(), files, List.of(module.enumValues()), List.of(module.fieldProperties()),
                List.of(module.inputProperties()), module, module.root());
    }

    /**
     * @param classLoader the class loader
     * @return the modules on the classpath, ordered by id, a module that is on the classpath twice
     * once
     */
    static List<GraphQLModules> load(ClassLoader classLoader) {
        Map<String, GraphQLModules> modules = new TreeMap<>();
        for (GeneratedGraphQLModule module : SoftServiceLoader.load(GeneratedGraphQLModule.class, classLoader).disableFork().collectAll()) {
            modules.putIfAbsent(module.id(), of(module));
        }
        return List.copyOf(modules.values());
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
