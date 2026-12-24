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
package io.micronaut.graphql.scalars

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import spock.lang.TempDir

import javax.tools.JavaFileObject
import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

/**
 * The schema that the processor generates for a module that compiles against this one.
 */
class CodeFirstScalarsSpec extends AbstractTypeElementSpec {

    static final String PROFILE = ["Instant", "LocalDate", "LocalTime", "OffsetTime", "OffsetDateTime", "ZonedDateTime"]
            .collect { "java.time.$it=$it" }.join(",")

    static final String API = '''
        package test;

        import io.micronaut.graphql.annotation.*;
        import java.net.URL;
        import java.time.*;
        import java.util.*;

        @GraphQLApi
        class Api {
            @Query LocalDate localDate(LocalDate value) { return value; }
            @Query UUID uuid() { return UUID.randomUUID(); }
            @Query Integer integer() { return 1; }
            @Query Double number() { return 1.0; }
            @Query LocalTime localTime() { return LocalTime.NOON; }
            @Query OffsetTime offsetTime() { return OffsetTime.MIN; }
            @Query LocalDateTime localDateTime() { return LocalDateTime.MIN; }
            @Query Instant instant() { return Instant.EPOCH; }
            @Query OffsetDateTime offsetDateTime() { return OffsetDateTime.MIN; }
            @Query ZonedDateTime zonedDateTime() { return null; }
            @Query URL url() { return null; }
            @Query Duration duration() { return Duration.ZERO; }
            @Query Period period() { return Period.ZERO; }
            @Query Year year() { return Year.of(2026); }
            @Query YearMonth yearMonth() { return YearMonth.of(2026, 12); }
            @Query Currency currency() { return null; }
            @Query Locale language() { return Locale.ROOT; }
        }
    '''

    Map<String, String> options = ["micronaut.graphql.schema.mode": "code-first"]
    List<Path> libraries = []

    @TempDir
    Path tempDir

    void "the module renames no scalar, and maps the types that no built-in scalar covers"() {
        when:
        String sdl = generate(API)

        then:
        [
                "localDate(value: Date): Date", "uuid: ID", "integer: Int", "number: Float", "localTime: Time",
                "offsetTime: Time", "localDateTime: LocalDateTime", "instant: DateTime", "offsetDateTime: DateTime",
                "zonedDateTime: DateTime", "url: Url", "duration: Duration", "period: Period", "year: Year",
                "yearMonth: YearMonth", "currency: Currency", "language: Locale"
        ].every { sdl.contains(it) }
        !sdl.contains("scalar LocalDate\n")
        !sdl.contains("scalar UUID")
    }

    void "the processor option gives the java.time types the names of the module"() {
        given:
        options["micronaut.graphql.schema.scalars"] = PROFILE

        when:
        String sdl = generate(API)

        then:
        [
                "localDate(value: LocalDate): LocalDate", "localTime: LocalTime", "offsetTime: OffsetTime",
                "instant: Instant", "offsetDateTime: OffsetDateTime", "zonedDateTime: ZonedDateTime",
                "localDateTime: LocalDateTime"
        ].every { sdl.contains(it) }
        !sdl.contains("scalar Date\n")
        !sdl.contains("scalar DateTime\n")
    }

    void "an application with the profile runs with the scalars of the module"() {
        given:
        Path source = Files.createDirectory(tempDir.resolve("test")).resolve("Api.java")
        Files.writeString(source, API)
        Path output = Files.createDirectory(tempDir.resolve("classes"))
        // a JVM of its own would see neither these test classes nor the module of their schema
        assert ToolProvider.systemJavaCompiler.run(null, null, null, "-proc:full", "-d", output.toString(), "-classpath", classpath(),
                "-Amicronaut.graphql.schema.mode=code-first", "-Amicronaut.graphql.schema.scalars=$PROFILE",
                source.toString()) == 0
        URL[] urls = (classpath().split(File.pathSeparator).collect { new File(it).toURI().toURL() } + output.toUri().toURL()) as URL[]
        URLClassLoader loader = new URLClassLoader(urls, ClassLoader.platformClassLoader)
        ClassLoader previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = loader
        def context = loader.loadClass("io.micronaut.context.ApplicationContext").builder().classLoader(loader).start()

        when:
        def executor = context.getBean(loader.loadClass("io.micronaut.graphql.GraphQLExecutor"))
        def request = loader.loadClass("io.micronaut.graphql.GraphQLRequest")
                .builder('{ localDate(value: "2026-12-11") instant year }').build()
        def result = executor.execute(request).toCompletableFuture().join()

        then:
        result.errors == []
        result.data.collectEntries { field, value -> [field, value.toString()] } ==
                [localDate: "2026-12-11", instant: "1970-01-01T00:00:00Z", year: "2026"]

        cleanup:
        context?.close()
        Thread.currentThread().contextClassLoader = previous
        loader?.close()
    }

    void "the mapping of another library for the same type wins"() {
        given: "a library whose descriptor sorts before the module's"
        Path library = Files.createDirectory(tempDir.resolve("library"))
        Path source = library.resolve("ApplicationScalars.java")
        Files.writeString(source, '''
            package io.micronaut.graphql.scalars;

            @io.micronaut.graphql.annotation.GraphQLScalars("java.net.URL=Link")
            public final class ApplicationScalars {}
        ''')
        assert ToolProvider.systemJavaCompiler.run(null, null, null, "-proc:none", "-d", library.toString(),
                "-classpath", System.getProperty("java.class.path"), source.toString()) == 0
        Files.delete(source)
        libraries << library

        when:
        String sdl = generate(API)

        then:
        sdl.contains("url: Link")
        !sdl.contains("scalar Url")
    }

    private String generate(String source) {
        JavaFileObject file = newJavaParser().generate("test.Api", source)
                .find { it.toUri().toString().matches(".*/META-INF/micronaut/graphql/generated/[^/]+/schema\\.graphqls") }
        file.getCharContent(true).toString()
    }

    /**
     * @return the class path without the test classes, whose schema-first application would be a
     * module of a dependency
     */
    private String classpath() {
        (System.getProperty("java.class.path").split(File.pathSeparator)
                .findAll { !(it ==~ '.*[/\\\\]build[/\\\\](classes[/\\\\]\\w+|resources)[/\\\\]test') }
                + libraries*.toString()).join(File.pathSeparator)
    }

    @Override
    protected JavaParser newJavaParser() {
        Map<String, String> processorOptions = new LinkedHashMap<>(options)
        String compileClasspath = classpath()
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> compilerOptions = new LinkedHashSet<>(super.getCompilerOptions())
                processorOptions.each { name, value -> compilerOptions << "-A$name=$value".toString() }
                compilerOptions << "-classpath"
                compilerOptions << compileClasspath
                return compilerOptions
            }
        }
    }
}
