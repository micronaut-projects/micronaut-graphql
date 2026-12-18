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
import io.micronaut.graphql.binding.GeneratedGraphQLModule

import javax.tools.Diagnostic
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
     * The processor options of a module without schema files, so the schema is generated, named test.
     */
    static final List<String> CODE_FIRST = ["-Amicronaut.graphql.schema.mode=code-first", "-Amicronaut.graphql.module=test"]

    /**
     * Compiles a module without schema files, so the schema is generated, named test.
     */
    @Override
    protected JavaParser newJavaParser() {
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> options = new LinkedHashSet<>(super.getCompilerOptions())
                options.addAll(CODE_FIRST)
                return options
            }
        }
    }

    /**
     * Compiles a class with the annotation processors, and writes what the compilation generates
     * to a directory, as the classes of a module, and its warnings to a list.
     */
    protected Path compile(String className, String source, List<String> warnings = []) {
        return compileWith(newJavaParser(), className, source, warnings)
    }

    /**
     * Compiles a class as {@link #compile} does, but as a module whose schema is the SDL files of
     * a directory, named test.
     */
    protected Path compileSchemaFirst(String className, String source, Path schemaDir) {
        JavaParser parser = new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> options = new LinkedHashSet<>(super.getCompilerOptions())
                options << "-Amicronaut.graphql.schema.mode=schema-first"
                options << "-Amicronaut.graphql.schema.dir=" + schemaDir
                options << "-Amicronaut.graphql.module=test"
                return options
            }
        }
        return compileWith(parser, className, source, [])
    }

    /**
     * Compiles a class as {@link #compile} does, with annotation processor options of its own as well.
     */
    protected Path compileWithOptions(String className, String source, List<String> processorOptions) {
        JavaParser parser = new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> options = new LinkedHashSet<>(super.getCompilerOptions())
                options.addAll(CODE_FIRST)
                options.addAll(processorOptions)
                return options
            }
        }
        return compileWith(parser, className, source, [])
    }

    private static Path compileWith(JavaParser javaParser, String className, String source, List<String> warnings) {
        Path output = Files.createTempDirectory("classes")
        javaParser.withCloseable { parser ->
            write(parser.generate(className, source), output)
            warnings.addAll(parser.diagnosticCollector.diagnostics
                .findAll { it.kind == Diagnostic.Kind.WARNING || it.kind == Diagnostic.Kind.MANDATORY_WARNING }
                .collect { it.getMessage(Locale.ROOT) })
        }
        return output
    }

    /**
     * Compiles a class as {@link #compile} does, but as a module that does not have Micronaut
     * GraphQL for MicroProfile on its annotation processor path: with the processors loaded apart,
     * from the classpath of the tests without the classes of this module.
     */
    protected static Path compileWithoutMappers(String className, String source) {
        return compileWithout(className, source) { String entry ->
            entry.contains("graphql-microprofile" + File.separator + "build") || new File(entry).name.startsWith("micronaut-graphql-microprofile")
        }
    }

    /**
     * Compiles a class as {@link #compile} does, but without the entries of the classpath of the
     * tests that are left out, such as an annotation processor: with the processors loaded apart,
     * from the other entries.
     */
    protected static Path compileWithout(String className, String source, Closure<Boolean> leftOut) {
        Path output = Files.createTempDirectory("classes")
        String classPath = System.getProperty("java.class.path")
        List<String> entries = classPath.split(File.pathSeparator).findAll { String entry -> !leftOut.call(entry) }
        URLClassLoader processors = new URLClassLoader(entries.collect { new File(it).toURI().toURL() } as URL[], ClassLoader.platformClassLoader)
        Thread thread = Thread.currentThread()
        ClassLoader contextClassLoader = thread.contextClassLoader
        System.setProperty("java.class.path", entries.join(File.pathSeparator))
        thread.contextClassLoader = processors
        try {
            // the parser of the processors' class loader, with the processor options of the module:
            // javac reads them only from the compiler, not from system properties
            String options = CODE_FIRST.collect { "'" + it + "'" }.join(", ")
            Class<?> parserClass = new GroovyClassLoader(processors).parseClass("""
                class OptionsJavaParser extends io.micronaut.annotation.processing.test.JavaParser {
                    @Override
                    protected Set<String> getCompilerOptions() {
                        Set<String> options = new LinkedHashSet<>(super.getCompilerOptions())
                        options.addAll([$options])
                        return options
                    }
                }
                """)
            def parser = parserClass.getDeclaredConstructor().newInstance()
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

    /**
     * @return the bound properties of a kind, {@code field} or {@code input}, or the enum values,
     * {@code enum}, that the class the processor generated for the module named test lists
     */
    protected static List<String> index(Path module, String kind) {
        URLClassLoader loader = new URLClassLoader([module.toUri().toURL()] as URL[], CompilingSpec.classLoader)
        try {
            GeneratedGraphQLModule generated = (GeneratedGraphQLModule) loader.loadClass("io.micronaut.graphql.generated.GraphQLSchema_test")
                    .getDeclaredConstructor().newInstance()
            String[] values = kind == "field" ? generated.fieldProperties() : kind == "input" ? generated.inputProperties() : generated.enumValues()
            return values.toList()
        } finally {
            loader.close()
        }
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
