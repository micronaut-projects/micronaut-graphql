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
import spock.lang.Shared
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path

/**
 * The same code-first API, written in Java, Groovy and Kotlin, generates the same schema.
 *
 * <p>Each directory of {@code src/test/resources/corpus} is a case: the API as {@code Api.java}, which
 * Groovy compiles as well unless there is an {@code Api.groovy}, and as {@code Api.kt}, which both KSP
 * and kapt compile, and its schema as {@code schema.graphqls}. Where the guide documents that a tool
 * generates another schema, that is {@code schema-<tool>.graphqls}, whose first line says why.</p>
 */
class LanguageCorpusSpec extends AbstractSampleSpec {

    static final Path CORPUS = Path.of(LanguageCorpusSpec.getResource("/corpus").toURI())

    static final List<String> TOOLS = ["java", "groovy", "ksp", "kapt"]

    /**
     * The modules that do not generate the schema of their case yet, and why.
     */
    static final Map<String, String> KNOWN_FAILURES = [
            "unions-kapt": "the stubs of kapt do not tell that an interface is sealed"
    ]

    @Shared
    @TempDir
    Path corpusDir

    @Shared
    BuildResult result

    void setup() {
        // one build compiles all the cases, each with each tool as a module of its own
        projectDir = corpusDir
        result = result ?: buildCorpus()
    }

    void "#module generates the schema of its case"() {
        expect:
        assert compiled(module): errors(module)
        generatedSchema(module) == expectedSchema(module)

        where:
        module << modules() - KNOWN_FAILURES.keySet()
    }

    void "#module is a known failure, as #reason"() {
        expect: "a case that passes is no longer listed"
        !compiled(module) || generatedSchema(module) != expectedSchema(module)

        where:
        [module, reason] << KNOWN_FAILURES.collect { [it.key, it.value] }
    }

    /**
     * @return a module for each case and tool, such as {@code nullability-ksp}
     */
    static List<String> modules() {
        List<String> names = CORPUS.toFile().list().sort()
        return [names, TOOLS].combinations { name, tool -> "$name-$tool" as String }
    }

    static String expectedSchema(String module) {
        def (name, tool) = module.split("-")
        Path documented = CORPUS.resolve("$name/schema-${tool}.graphqls")
        return withoutComments(Files.exists(documented) ? documented : CORPUS.resolve("$name/schema.graphqls"))
    }

    boolean compiled(String module) {
        // the build does not reach the task when the compiler fails, which can be after the schema is written
        return result.task(":$module:classes") != null
    }

    /**
     * @return what the build printed from the first task of the module on that failed
     */
    String errors(String module) {
        return result.output.readLines().dropWhile { !(it.contains(":$module:") && it.contains("FAILED")) }.take(20).join("\n")
    }

    String generatedSchema(String module) {
        Path schema = Files.walk(projectDir.resolve("$module/build")).withCloseable {
            it.filter { it.endsWith("META-INF/micronaut/graphql/generated/corpus/schema.graphqls") }.findFirst().get()
        }
        return withoutComments(schema)
    }

    static String withoutComments(Path sdl) {
        return Files.readAllLines(sdl).findAll { !it.startsWith("#") }.join("\n").trim()
    }

    BuildResult buildCorpus() {
        settings(modules() as String[])
        // one worker, as Micronaut passes the options of a compilation as system properties, which those at the same time share
        file("gradle.properties", """
            org.gradle.jvmargs=-Xmx1g
            org.gradle.workers.max=1
            kotlin.compiler.execution.strategy=in-process
            """)
        file("build.gradle", """
            plugins {
                id 'org.jetbrains.kotlin.jvm' version '${kotlinVersion()}' apply false
                id 'org.jetbrains.kotlin.kapt' version '${kotlinVersion()}' apply false
                id 'com.google.devtools.ksp' version '${kspVersion()}' apply false
            }
            """)
        modules().each { module ->
            def (name, tool) = module.split("-")
            boolean kotlin = tool in ["ksp", "kapt"]
            Path source = CORPUS.resolve(name).resolve(kotlin ? "Api.kt" : "Api.$tool")
            file("$module/src/main/${kotlin ? "kotlin/app/Api.kt" : "$tool/app/Api.$tool"}",
                    Files.readString(Files.exists(source) ? source : source.resolveSibling("Api.java")))
            file("$module/build.gradle", moduleBuild(tool))
        }
        return runner("classes", "--continue").run()
    }

    static String moduleBuild(String tool) {
        Map<String, String> options = ["micronaut.graphql.schema.mode": "code-first", "micronaut.graphql.module": "corpus"]
        switch (tool) {
            case "java":
                return javaBuild("compileJava.options.compilerArgs += ${options.collect { "'-A$it'" }}")
            case "groovy":
                return """
                    plugins {
                        id 'groovy'
                    }
                    dependencies {
                        compileOnly ${files("groovy")}
                        implementation ${files("compile")}
                    }
                    compileGroovy.groovyOptions.with {
                        parameters = true
                        forkOptions.jvmArgs += ${options.collect { "'-D$it'" }}
                    }
                    """
            default:
                String arguments = options.collect { "arg('$it.key', '$it.value')" }.join("\n")
                return """
                    plugins {
                        id 'org.jetbrains.kotlin.jvm'
                        id '${tool == "ksp" ? "com.google.devtools.ksp" : "org.jetbrains.kotlin.kapt"}'
                    }
                    dependencies {
                        $tool ${files(tool == "ksp" ? "ksp" : "processor")}
                        implementation ${files("compile")}
                        compileOnly ${files("runtime")}
                    }
                    ${tool == "ksp" ? "ksp { $arguments }" : "kapt { arguments { $arguments } }"}
                    """
        }
    }
}
