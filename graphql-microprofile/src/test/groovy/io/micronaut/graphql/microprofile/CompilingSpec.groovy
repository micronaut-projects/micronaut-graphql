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
package io.micronaut.graphql.microprofile

import graphql.ExecutionResult
import graphql.GraphQL
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.annotation.processing.test.JavaParser

import javax.tools.JavaFileObject
import java.nio.file.Files
import java.nio.file.Path

/**
 * Compiles classes with the annotation processors into directories, as the classes of modules,
 * and runs GraphQL against them.
 */
abstract class CompilingSpec extends AbstractTypeElementSpec {

    /**
     * The schema that the processor generates for a module compiled by a test.
     */
    static final String GENERATED = "META-INF/micronaut/graphql/generated/test/schema.graphqls"

    /**
     * Compiles a module without schema files, so the schema is generated, named test.
     */
    @Override
    protected JavaParser newJavaParser() {
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> options = new LinkedHashSet<>(super.getCompilerOptions())
                options << "-Amicronaut.graphql.schema.mode=code-first"
                options << "-Amicronaut.graphql.module=test"
                return options
            }
        }
    }

    /**
     * Compiles a class with the annotation processors, and writes what the compilation generates
     * to a directory, as the classes of a module.
     */
    protected Path compile(String className, String source) {
        Path output = Files.createTempDirectory("classes")
        newJavaParser().withCloseable { parser ->
            write(parser.generate(className, source), output)
        }
        return output
    }

    /**
     * Compiles a class as {@link #compile} does, but as a module that does not have Micronaut
     * GraphQL for MicroProfile on its annotation processor path: with the processors loaded apart,
     * from the classpath of the tests without the classes of this module.
     */
    protected static Path compileWithoutMappers(String className, String source) {
        Path output = Files.createTempDirectory("classes")
        String classPath = System.getProperty("java.class.path")
        List<String> entries = classPath.split(File.pathSeparator).findAll { String entry ->
            !entry.contains("graphql-microprofile" + File.separator + "build") && !new File(entry).name.startsWith("micronaut-graphql-microprofile")
        }
        URLClassLoader processors = new URLClassLoader(entries.collect { new File(it).toURI().toURL() } as URL[], ClassLoader.platformClassLoader)
        Thread thread = Thread.currentThread()
        ClassLoader contextClassLoader = thread.contextClassLoader
        System.setProperty("java.class.path", entries.join(File.pathSeparator))
        thread.contextClassLoader = processors
        try {
            def parser = processors.loadClass("io.micronaut.annotation.processing.test.JavaParser").getDeclaredConstructor().newInstance()
            try {
                write(parser.generate(className, source), output)
            } finally {
                parser.close()
            }
        } finally {
            thread.contextClassLoader = contextClassLoader
            System.setProperty("java.class.path", classPath)
            processors.close()
        }
        return output
    }

    /**
     * Compiles with a dependency on the classpath.
     */
    protected static <T> T withClassPath(Path dependency, Closure<T> build) {
        String classPath = System.getProperty("java.class.path")
        // the test compiler has no -classpath option, so javac reads this property
        System.setProperty("java.class.path", classPath + File.pathSeparator + dependency)
        try {
            return build.call()
        } finally {
            System.setProperty("java.class.path", classPath)
        }
    }

    /**
     * Starts an application context with the classes of the modules.
     */
    protected ApplicationContext start(Map<String, Object> properties = [:], Path... modules) {
        URLClassLoader loader = new URLClassLoader(modules.collect { it.toUri().toURL() } as URL[], getClass().classLoader)
        return ApplicationContext.builder().classLoader(loader).properties(properties).start()
    }

    /**
     * Runs a query against the classes of the modules.
     */
    protected ExecutionResult execute(String query, Path... modules) {
        ApplicationContext context = start([:], modules)
        try {
            return context.getBean(GraphQL).execute(query)
        } finally {
            context.close()
        }
    }

    /**
     * Runs a query against the classes of the modules, which must succeed.
     */
    protected Map<String, Object> query(String query, Path... modules) {
        ExecutionResult result = execute(query, modules)
        assert result.errors.empty
        return result.data
    }

    protected static String schema(Path module) {
        return Files.readString(module.resolve(GENERATED))
    }

    private static void write(Iterable<? extends JavaFileObject> files, Path output) {
        for (JavaFileObject file : files) {
            // the path of the file, after the location it was written to
            String path = file.toUri().path.replaceFirst('^/[A-Z_]+/', '')
            InputStream content
            try {
                content = file.openInputStream()
            } catch (FileNotFoundException ignored) {
                // a file that was opened for writing but not written
                continue
            }
            Path target = output.resolve(path)
            Files.createDirectories(target.parent)
            content.withCloseable { Files.copy(it, target) }
        }
    }
}
