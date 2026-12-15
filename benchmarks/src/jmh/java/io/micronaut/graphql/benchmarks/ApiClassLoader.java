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
package io.micronaut.graphql.benchmarks;

import java.util.List;

/**
 * The class loader of the context of a benchmark API: it hides the classes that the annotation
 * processor generated for the other API module, which the benchmark jar also has, so that the
 * context builds the schema of its own module from its generated class, as an application with one
 * module does, rather than merging the schemas of both. The service loader of Micronaut skips a
 * service whose class cannot be loaded.
 */
final class ApiClassLoader extends ClassLoader {

    private static final String GENERATED = "io.micronaut.graphql.generated.GraphQLSchema_";

    private final List<String> hidden;

    /**
     * @param parent the class loader of the benchmarks
     * @param hidden the ids of the modules whose generated classes are hidden
     */
    ApiClassLoader(ClassLoader parent, List<String> hidden) {
        super(parent);
        this.hidden = hidden.stream().map(id -> GENERATED + id).toList();
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        for (String prefix : hidden) {
            // the class of the module, and those of the parts of a large schema
            if (name.equals(prefix) || name.startsWith(prefix + "_")) {
                throw new ClassNotFoundException(name);
            }
        }
        return super.loadClass(name, resolve);
    }
}
