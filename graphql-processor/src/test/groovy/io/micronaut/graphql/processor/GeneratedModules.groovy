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
package io.micronaut.graphql.processor

import io.micronaut.graphql.binding.GeneratedGraphQLModule

import javax.tools.JavaFileObject

/**
 * Loads the class that a compilation generated for its module.
 */
final class GeneratedModules {

    private static final String OUTPUT = "mem:///CLASS_OUTPUT/"

    private GeneratedModules() {
    }

    /**
     * @param files the files of a compilation
     * @return an instance of the class generated for the module, defined with the test's classes
     */
    static GeneratedGraphQLModule load(Iterable<? extends JavaFileObject> files) {
        Map<String, byte[]> classes = [:]
        for (JavaFileObject file : files) {
            String uri = file.toUri().toString()
            if (uri.startsWith(OUTPUT + "io/micronaut/graphql/generated/" + GeneratedModuleWriter.CLASS_PREFIX) && uri.endsWith(".class")) {
                String name = uri.substring(OUTPUT.length(), uri.length() - ".class".length()).replace('/', '.')
                classes[name] = file.openInputStream().withCloseable { it.readAllBytes() }
            }
        }
        // the classes of the parts of a large schema are named after it
        String main = classes.keySet().min { it.length() }
        assert main != null: "no generated class in " + files*.toUri()
        ClassLoader loader = new ClassLoader(GeneratedModules.classLoader) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] bytes = classes[name]
                if (bytes == null) {
                    throw new ClassNotFoundException(name)
                }
                return defineClass(name, bytes, 0, bytes.length)
            }
        }
        return (GeneratedGraphQLModule) loader.loadClass(main).getDeclaredConstructor().newInstance()
    }
}
