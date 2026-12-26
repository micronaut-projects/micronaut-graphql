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

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import spock.lang.TempDir

import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

class ScalarDescriptorSpec extends AbstractTypeElementSpec {

    Map<String, String> options = [:]
    List<Path> classpath = []

    @TempDir
    Path tempDir

    void "discovers scalar mappings from @GraphQLScalars on the compile classpath"() {
        given:
        Path library = Files.createTempDirectory(tempDir, "scalars-lib")
        Path descriptorSource = library.resolve("SampleScalars.java")
        Files.writeString(descriptorSource, '''
            package io.micronaut.graphql.scalars;

            import io.micronaut.graphql.annotation.GraphQLScalars;

            @GraphQLScalars({
                "java.net.URI=Url",
                "java.time.LocalDate=LocalDate"
            })
            public final class SampleScalars {}
        ''')
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path"), descriptorSource.toString())
        assert result == 0
        Files.delete(descriptorSource)
        classpath << library
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "annotatedDescriptors"

        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import java.net.URI;
            import java.time.LocalDate;

            @GraphQLApi
            class Api {
                @Query
                URI homepage() { return URI.create("https://micronaut.io"); }

                @Query
                LocalDate published() { return LocalDate.now(); }
            }
        ''')

        then:
        sdl.contains("scalar Url")
        sdl.contains("scalar LocalDate")
        !sdl.contains("scalar Date")
        sdl.contains("homepage: Url")
        sdl.contains("published: LocalDate")

        cleanup:
        classpath.remove(library)
    }

    void "discovers scalar mappings from META-INF/micronaut/graphql/scalars.properties in code-first mode"() {
        given:
        Path descriptor = tempDir.resolve(ScalarDescriptors.RESOURCE_PATH)
        Files.createDirectories(descriptor.parent)
        Files.writeString(descriptor, """
            # Sample extended scalars descriptor
            java.net.URI=Url
            java.time.LocalDate=LocalDate
        """)
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "descriptors"
        ClassLoader previous = Thread.currentThread().getContextClassLoader()
        URLClassLoader descriptorLoader = new URLClassLoader([tempDir.toUri().toURL()] as URL[], previous)
        Thread.currentThread().setContextClassLoader(descriptorLoader)

        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import java.net.URI;
            import java.time.LocalDate;

            @GraphQLApi
            class Api {
                @Query
                URI homepage() { return URI.create("https://micronaut.io"); }

                @Query
                LocalDate published() { return LocalDate.now(); }
            }
        ''')

        then:
        sdl.contains("scalar Url")
        sdl.contains("scalar LocalDate")
        !sdl.contains("scalar Date")
        sdl.contains("homepage: Url")
        sdl.contains("published: LocalDate")

        cleanup:
        Thread.currentThread().setContextClassLoader(previous)
        descriptorLoader.close()
    }

    void "processor option and @GraphQLScalar override META-INF/micronaut/graphql/scalars.properties"() {
        given:
        Path descriptor = tempDir.resolve(ScalarDescriptors.RESOURCE_PATH)
        Files.createDirectories(descriptor.parent)
        Files.writeString(descriptor, """
            java.net.URI=Url
            java.time.Duration=IsoDuration
            java.time.Period=IsoPeriod
        """)
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "precedence"
        options[GraphQLApiVisitor.SCALARS_OPTION] = "java.net.URI=Link"
        ClassLoader previous = Thread.currentThread().getContextClassLoader()
        URLClassLoader descriptorLoader = new URLClassLoader([tempDir.toUri().toURL()] as URL[], previous)
        Thread.currentThread().setContextClassLoader(descriptorLoader)

        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;
            import java.net.URI;
            import java.time.Duration;
            import java.time.Period;

            @GraphQLApi
            class Api {
                @Query
                URI homepage() { return URI.create("https://micronaut.io"); }

                @Query
                @GraphQLScalar("CustomDuration")
                Duration duration() { return Duration.ZERO; }

                @Query
                Period period() { return Period.ZERO; }
            }
        ''')

        then:
        sdl.contains("homepage: Link")
        sdl.contains("duration: CustomDuration")
        sdl.contains("period: IsoPeriod")
        !sdl.contains("scalar Url")
        !sdl.contains("scalar IsoDuration")

        cleanup:
        Thread.currentThread().setContextClassLoader(previous)
        descriptorLoader.close()
    }

    void "malformed scalar descriptor entry fails compilation"() {
        given:
        Path descriptor = tempDir.resolve(ScalarDescriptors.RESOURCE_PATH)
        Files.createDirectories(descriptor.parent)
        Files.writeString(descriptor, "java.net.URI\n")
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "invalid"
        ClassLoader previous = Thread.currentThread().getContextClassLoader()
        URLClassLoader descriptorLoader = new URLClassLoader([tempDir.toUri().toURL()] as URL[], previous)
        Thread.currentThread().setContextClassLoader(descriptorLoader)

        when:
        generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                String hello() { return "hi"; }
            }
        ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Invalid entry in")
        e.message.contains("Expected fully.qualified.Type=ScalarName")

        cleanup:
        Thread.currentThread().setContextClassLoader(previous)
        descriptorLoader.close()
    }

    void "two scalar descriptors that disagree on a type: #description"() {
        given:
        List<URL> urls = [first, second].withIndex().collect { scalar, i ->
            Path descriptor = tempDir.resolve("lib$i").resolve(ScalarDescriptors.RESOURCE_PATH)
            Files.createDirectories(descriptor.parent)
            Files.writeString(descriptor, "java.net.URI=$scalar\n")
            tempDir.resolve("lib$i").toUri().toURL()
        }
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "conflict"
        if (option) {
            options[GraphQLApiVisitor.SCALARS_OPTION] = option
        }
        ClassLoader previous = Thread.currentThread().getContextClassLoader()
        URLClassLoader descriptorLoader = new URLClassLoader(urls as URL[], previous)
        Thread.currentThread().setContextClassLoader(descriptorLoader)

        when:
        String sdl = null
        String failure = null
        try {
            sdl = generate('''
                package test;

                import io.micronaut.graphql.annotation.*;
                import java.net.URI;

                @GraphQLApi
                class Api {
                    @Query
                    URI homepage() { return URI.create("https://micronaut.io"); }

                    @Query
                    URI mirror() { return homepage(); }
                }
            ''')
        } catch (RuntimeException e) {
            failure = e.message
        }

        then:
        if (expected) {
            assert sdl.contains("homepage: " + expected)
        } else {
            assert failure.contains("Conflicting GraphQL scalar mappings of java.net.URI")
            assert failure.contains("'Url' in " + urls[0])
            assert failure.contains("'Link' in " + urls[1])
            assert failure.contains(GraphQLApiVisitor.SCALARS_OPTION)
            assert failure.count("Conflicting GraphQL scalar mappings") == 1
        }

        cleanup:
        Thread.currentThread().setContextClassLoader(previous)
        descriptorLoader.close()

        where:
        description            | first | second | option              | expected
        "the build fails"      | "Url" | "Link" | null                | null
        "the option chooses"   | "Url" | "Link" | "java.net.URI=Href" | "Href"
        "they agree after all" | "Url" | "Url"  | null                | "Url"
    }

    void "two scalar descriptors that disagree on a type that the schema does not use build"() {
        given:
        List<URL> urls = ["Url", "Link"].withIndex().collect { scalar, i ->
            Path descriptor = tempDir.resolve("lib$i").resolve(ScalarDescriptors.RESOURCE_PATH)
            Files.createDirectories(descriptor.parent)
            Files.writeString(descriptor, "java.net.URI=$scalar\n")
            tempDir.resolve("lib$i").toUri().toURL()
        }
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "unusedConflict"
        ClassLoader previous = Thread.currentThread().getContextClassLoader()
        URLClassLoader descriptorLoader = new URLClassLoader(urls as URL[], previous)
        Thread.currentThread().setContextClassLoader(descriptorLoader)

        when:
        String sdl = generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                String hello() { return "hi"; }
            }
        ''')

        then:
        sdl.contains("hello: String")

        cleanup:
        Thread.currentThread().setContextClassLoader(previous)
        descriptorLoader.close()
    }

    void "two entries of @GraphQLScalars that disagree on a used type fail the build"() {
        given:
        Path library = Files.createTempDirectory(tempDir, "scalars-lib")
        Path descriptorSource = library.resolve("ConflictingScalars.java")
        Files.writeString(descriptorSource, '''
            package io.micronaut.graphql.scalars;

            import io.micronaut.graphql.annotation.GraphQLScalars;

            @GraphQLScalars({"java.net.URI=Url", "java.net.URI=Link"})
            public final class ConflictingScalars {}
        ''')
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path"), descriptorSource.toString())
        assert result == 0
        Files.delete(descriptorSource)
        classpath << library
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "annotationConflict"

        when:
        generate('''
            package test;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            class Api {
                @Query
                java.net.URI homepage() { return java.net.URI.create("https://micronaut.io"); }
            }
        ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("'Url' in io.micronaut.graphql.scalars.ConflictingScalars entry 1")
        e.message.contains("'Link' in io.micronaut.graphql.scalars.ConflictingScalars entry 2")
    }

    void "the scalar that @GraphQLScalar names is used for a type whose descriptors disagree: #use"() {
        given:
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "declared"

        when:
        String sdl = withDescriptors([["test.Coordinates=Place", "test.Area=Region", "java.net.URI=Url"],
                                      ["test.Coordinates=Spot", "test.Area=Zone", "java.net.URI=Href"]]) { generate(api(use)) }

        then:
        sdl.contains("  output: " + type + "\n")
        sdl.contains("  input(value: " + type + "): String\n")

        where:
        use                                                    | type
        'Coordinates'                                          | 'Point'
        'List<Coordinates>'                                    | '[Point]'
        '@GraphQLScalar("Shape") Area'                         | 'Shape'
        '@GraphQLScalar("Link") URI'                           | 'Link'
        '@GraphQLScalar("Link") Optional<URI>'                 | 'Link'
        '@GraphQLScalar("Link") List<URI>'                     | '[Link]'
        '@GraphQLScalar("Link") List<List<URI>>'               | '[[Link]]'
        '@GraphQLScalar("Link") List<Optional<URI>>'           | '[Link]'
        '@GraphQLScalar("Link") URI[]'                         | '[Link]'
        'List<@GraphQLScalar("Link") URI>'                     | '[Link]'
        '@GraphQLId URI'                                       | 'ID'
        '@GraphQLId List<URI>'                                 | '[ID]'
        '@GraphQLId Area'                                      | 'ID'
        'Optional<@GraphQLId Area>'                            | 'ID'
        '@GraphQLId List<Area>'                                | '[ID]'
        '@GraphQLId Coordinates'                               | 'Point'
        '@GraphQLId @GraphQLScalar("Shape") Area'              | 'Shape'
    }

    void "@GraphQLScalar takes precedence over the option: #use"() {
        given:
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "declaredOverOption"
        options[GraphQLApiVisitor.SCALARS_OPTION] = "test.Coordinates=Place,test.Area=Region,java.net.URI=Url"

        when:
        String sdl = generate(api(use))

        then:
        sdl.contains("  output: " + type + "\n")
        sdl.contains("  input(value: " + type + "): String\n")

        where:
        use                                   | type
        'Coordinates'                         | 'Point'
        '@GraphQLScalar("Shape") Coordinates' | 'Shape'
        'Area'                                | 'Region'
        '@GraphQLScalar("Shape") Area'        | 'Shape'
        '@GraphQLScalar("Shape") List<Coordinates>' | '[Point]'
        'List<@GraphQLScalar("Shape") Coordinates>' | '[Shape]'
        '@GraphQLScalar("Shape") List<Area>'  | '[Shape]'
        '@GraphQLId Area'                     | 'ID'
        '@GraphQLScalar("Link") List<URI>'    | '[Link]'
        'List<URI>'                           | '[Url]'
    }

    void "a type whose descriptors disagree fails the build where the schema needs its scalar: #use"() {
        given:
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "chosen"

        when:
        withDescriptors([["test.Area=Region", "java.net.URI=Url"], ["test.Area=Zone", "java.net.URI=Href"]]) { generate(api(use)) }

        then:
        def e = thrown(RuntimeException)
        e.message.count("Conflicting GraphQL scalar mappings of " + type) == 1

        where:
        use                   | type
        'URI'                 | 'java.net.URI'
        'Optional<URI>'       | 'java.net.URI'
        'List<URI>'           | 'java.net.URI'
        'URI[]'               | 'java.net.URI'
        'List<Optional<URI>>' | 'java.net.URI'
        'Area'                | 'test.Area'
        'List<Area>'          | 'test.Area'
    }

    void "a type whose descriptors disagree binds to the scalar that an SDL file names: #use to #type"() {
        given:
        Path schemaDir = Files.createDirectories(tempDir.resolve("schema"))
        Files.writeString(schemaDir.resolve("schema.graphqls"),
                "scalar Url scalar Upload type Query { output: " + output + " input(value: " + type + "): String }")
        options[GraphQLApiVisitor.SCHEMA_DIR_OPTION] = schemaDir.toString()

        when:
        withDescriptors([["test.Handle=Url", "test.Area=Region", "test.Asset=" + first],
                         ["test.Handle=Href", "test.Area=Zone", "test.Asset=" + second]]) { newJavaParser().generate("test.Api", api(use)) }

        then:
        noExceptionThrown()

        where:
        use            | type     | output   | first    | second
        'Handle'       | 'ID'     | 'ID'     | 'A'      | 'B'
        'Handle'       | 'String' | 'String' | 'A'      | 'B'
        'Handle'       | 'Url'    | 'Url'    | 'A'      | 'B'
        'List<Handle>' | '[ID]'   | '[ID]'   | 'A'      | 'B'
        'Area'         | 'ID'     | 'ID'     | 'A'      | 'B'
        'Asset'        | 'Upload' | 'Upload' | 'Upload' | 'File'
        'Asset'        | 'Upload' | 'Upload' | 'File'   | 'Upload'
    }

    private static String api(String use) {
        '''
            package test;

            import io.micronaut.graphql.annotation.*;
            import java.net.URI;
            import java.util.*;

            @GraphQLScalar("Point")
            class Coordinates implements Iterable<Double> {
                public Iterator<Double> iterator() { return null; }
            }

            class Area implements Iterable<Double> {
                public Iterator<Double> iterator() { return null; }
            }

            class Handle {}

            class Asset {}

            @GraphQLApi
            class Api {
                @Query
                public ''' + use + ''' output() { return null; }

                @Query
                public String input(''' + use + ''' value) { return null; }
            }
        '''
    }

    /**
     * Runs the action with a scalars.properties for each list of lines on the path of the processor.
     */
    private Object withDescriptors(List<List<String>> descriptors, Closure<?> action) {
        List<URL> urls = descriptors.withIndex().collect { lines, i ->
            Path descriptor = tempDir.resolve("lib$i").resolve(ScalarDescriptors.RESOURCE_PATH)
            Files.createDirectories(descriptor.parent)
            Files.writeString(descriptor, lines.join("\n"))
            tempDir.resolve("lib$i").toUri().toURL()
        }
        ClassLoader previous = Thread.currentThread().getContextClassLoader()
        URLClassLoader descriptorLoader = new URLClassLoader(urls as URL[], previous)
        Thread.currentThread().setContextClassLoader(descriptorLoader)
        try {
            return action.call()
        } finally {
            Thread.currentThread().setContextClassLoader(previous)
            descriptorLoader.close()
        }
    }

    private String generate(String source) {
        def files = newJavaParser().generate("test.Api", source)
        JavaFileObject file = files.find { it.toUri().toString().matches(".*/META-INF/micronaut/graphql/generated/[^/]+/schema\\.graphqls") }
        return file?.getCharContent(true)?.toString()
    }

    @Override
    protected JavaParser newJavaParser() {
        Map<String, String> processorOptions = new LinkedHashMap<>(options)
        List<Path> libraries = new ArrayList<>(classpath)
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> compilerOptions = new LinkedHashSet<>(super.getCompilerOptions())
                processorOptions.each { name, value -> compilerOptions << ("-A" + name + "=" + value).toString() }
                if (libraries) {
                    compilerOptions << "-classpath"
                    compilerOptions << ([System.getProperty("java.class.path")] + libraries*.toString()).join(File.pathSeparator)
                }
                return compilerOptions
            }
        }
    }
}
