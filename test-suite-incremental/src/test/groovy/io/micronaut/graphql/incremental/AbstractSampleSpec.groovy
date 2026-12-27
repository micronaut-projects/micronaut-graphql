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
package io.micronaut.graphql.incremental

import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * Builds sample projects with Gradle, against the annotation processor and the libraries of this
 * repository, which the build passes as lists of files.
 */
abstract class AbstractSampleSpec extends Specification {

    @TempDir
    Path projectDir

    /**
     * Writes a file of the sample project.
     */
    Path file(String path, String content) {
        Path file = projectDir.resolve(path)
        Files.createDirectories(file.parent)
        Files.writeString(file, content.stripIndent())
        return file
    }

    String read(String path) {
        return Files.readString(projectDir.resolve(path))
    }

    boolean exists(String path) {
        return Files.exists(projectDir.resolve(path))
    }

    /**
     * @return the paths, relative to the build directory, of the classes and the resources that
     * the processor generated, in the outputs of the build and of the processor
     */
    List<String> generatedOutputs() {
        Path build = projectDir.resolve("build")
        return Files.walk(build)
                .filter { Files.isRegularFile(it) }
                .collect { build.relativize(it).toString().replace('\\', '/') }
                .findAll { !it.contains("kspCaches") }
                .findAll { path -> ["io/micronaut/graphql/generated/", "META-INF/micronaut/graphql/", "io.micronaut.graphql."].any { path.contains(it) } }
                .sort()
    }

    /**
     * @return the list of the resolver methods that the processor wrote for the module
     */
    String resolvers() {
        // the processor's output, and its copies in the compiler's output
        Set<String> lists = generatedOutputs().findAll { it.endsWith("/resolvers.txt") }.collect { read("build/" + it) } as Set
        assert lists.size() == 1: generatedOutputs()
        return lists.first()
    }

    /**
     * @param module the directory of a module of the sample, empty for a sample without modules
     * @return the schema that the processor generated for the module
     */
    String outputSchema(String module = "") {
        Path build = projectDir.resolve(module).resolve("build")
        // the processor's output, and its copies in the compiler's output, but not in the caches of KSP
        List<Path> files = Files.walk(build).withCloseable { paths ->
            paths.filter {
                // a path on Windows separates its names with backslashes
                String path = build.relativize(it).toString().replace('\\', '/')
                path.contains("META-INF/micronaut/graphql/generated/") && path.endsWith("/schema.graphqls") && !path.contains("kspCaches")
            }.toList()
        }
        assert !files.isEmpty(): "No generated schema in $build"
        // the directory of a schema is the module's id, so one of an earlier build differs even with the same text
        Set<List<String>> schemas = files.collect { [it.parent.fileName.toString(), Files.readString(it)] } as Set
        assert schemas.size() == 1: "The generated schemas differ: $files"
        return schemas.first()[1]
    }

    /**
     * @return the id of the module, which names the classes that the processor generated for it
     */
    String moduleId() {
        Set<String> ids = generatedOutputs().collect { (it =~ /GraphQLSchema_([A-Za-z0-9]+)/) }.findAll { it.find() }.collect { it.group(1) } as Set
        assert ids.size() == 1: generatedOutputs()
        return ids.first()
    }

    /**
     * Adds an SDL file, and the @GraphQLApi class that resolves its field.
     */
    void addExtra(String language) {
        file("src/main/resources/graphql/extra.graphqls", """
            extend type Query { extra: Int! }
            """)
        if (language == "java") {
            file("src/main/java/app/ExtraApi.java", """
                package app;

                @io.micronaut.graphql.annotation.GraphQLApi
                public class ExtraApi {
                    @io.micronaut.graphql.annotation.Query
                    public int extra() { return 2; }
                }
                """)
        } else {
            file("src/main/kotlin/app/ExtraApi.kt", """
                package app

                @io.micronaut.graphql.annotation.GraphQLApi
                open class ExtraApi {
                    @io.micronaut.graphql.annotation.Query
                    open fun extra(): Int = 2
                }
                """)
        }
    }

    /**
     * Checks that the outputs of the module that the build compiled before an SDL file and its
     * resolver were removed are gone: as the module is named by a hash of its @GraphQLApi
     * classes, those of the module are now named by another id.
     */
    void assertExtraRemoved(String before) {
        String after = moduleId()
        List<String> outputs = generatedOutputs()
        assert after != before
        assert outputs.every { !it.contains(before) }: outputs
        // the processor writes no index of the module, and no copies of its SDL files
        assert outputs.every { !it.contains("META-INF/micronaut/graphql/modules/") }: outputs
        assert outputs.findAll { it.contains("GraphQLSchema_") && it.endsWith(".class") }.size() == 1: outputs
    }

    void delete(String path) {
        Files.delete(projectDir.resolve(path))
    }

    /**
     * Adds a field to the schema of the Java sample, and a resolver of it.
     */
    void addTotal() {
        file("src/main/resources/graphql/schema.graphqls", """
            type Query { books: [Book!]! count: Int! total: Int! }
            type Book { title: String! }
            """)
        file("src/main/java/app/CountApi.java", """
            package app;

            import io.micronaut.graphql.annotation.*;

            @GraphQLApi
            public class CountApi {
                @Query
                public int count() { return 1; }

                @Query
                public int total() { return 2; }
            }
            """)
    }

    /**
     * Prints what Gradle tells about the incremental compilation, to the test's output.
     */
    static void report(BuildResult result) {
        println(result.output.readLines().findAll { line ->
            ["ncremental", "ecompil", "Full recompilation", "full rebuild", "dirty", "apt", "e: ", "error:"].any { line.contains(it) }
        }.join("\n"))
    }

    /**
     * @return whether Gradle compiled the Java classes incrementally, which it does not when an
     * annotation processor is not incremental
     */
    static boolean isIncremental(BuildResult result) {
        return !result.output.contains("Full recompilation is required")
                && !result.output.contains("support is disabled")
                && result.output.contains("Incremental compilation of")
    }

    BuildResult build(String... arguments) {
        return runner(arguments).build()
    }

    BuildResult fail(String... arguments) {
        return runner(arguments).buildAndFail()
    }

    GradleRunner runner(String... arguments) {
        // a sample is built right after an edit, before the file events that Gradle otherwise relies on arrive
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withTestKitDir(new File(System.getProperty("sample.testkit.dir")))
                .withArguments(arguments.toList() + ["--stacktrace", "--no-watch-fs"])
    }

    /**
     * @param name the name of a list of files that the build passes
     * @return a Gradle expression for the files
     */
    static String files(String name) {
        String path = System.getProperty("sample." + name + ".path")
        assert path != null
        return "files(" + path.split(File.pathSeparator).collect { "'" + it.replace('\\', '/') + "'" }.join(", ") + ")"
    }

    static String kotlinVersion() {
        return System.getProperty("sample.kotlin.version")
    }

    static String kspVersion() {
        return System.getProperty("sample.ksp.version")
    }

    /**
     * The settings of a sample, with the repositories of the plugins and libraries that the build
     * does not pass.
     */
    void settings(String... projects) {
        file("settings.gradle", """
            pluginManagement {
                repositories {
                    gradlePluginPortal()
                    mavenCentral()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    mavenCentral()
                }
            }
            rootProject.name = 'sample'
            ${projects.collect { "include '" + it + "'" }.join("\n")}
            """)
        file("gradle.properties", """
            org.gradle.jvmargs=-Xmx1g
            kotlin.daemon.jvmargs=-Xmx1g
            """)
    }

    /**
     * The build of a Java module compiled with the processor, which Micronaut tells Gradle to
     * compile incrementally.
     */
    static String javaBuild(String extra = "") {
        return """
            plugins {
                id 'java-library'
            }
            dependencies {
                annotationProcessor ${files("processor")}
                api ${files("compile")}
            }
            tasks.withType(JavaCompile).configureEach {
                options.compilerArgs += ['-Amicronaut.processing.incremental=true', '-parameters']
                inputs.files(fileTree('src/main/resources/graphql')).withPropertyName('graphqlSchema').withPathSensitivity(PathSensitivity.RELATIVE)
            }
            ${extra}
            """
    }
}
