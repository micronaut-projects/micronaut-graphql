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

import graphql.ExecutionResult
import graphql.GraphQL
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import io.micronaut.context.ApplicationContext

import javax.tools.JavaFileObject
import java.nio.file.Files
import java.nio.file.Path

/**
 * The API of MicroProfile GraphQL on the classpath without the mappers of
 * micronaut-graphql-microprofile, which map its annotations.
 */
class MicroProfileNameWithoutMappersSpec extends AbstractTypeElementSpec {

    void "without the mappers, a MicroProfile @Name names no field, beside a @GraphQLName or not, as the runtime does not read it"() {
        when: "the module is compiled code first, so the schema is generated"
        Path classes = compile("test.Api", '''
            package test;

            import io.micronaut.graphql.annotation.GraphQLApi;
            import io.micronaut.graphql.annotation.GraphQLName;
            import io.micronaut.graphql.annotation.Query;
            import org.eclipse.microprofile.graphql.Name;

            @GraphQLApi
            public class Api {
                @Query
                public Paint paint() { return new Paint(); }
            }

            @io.micronaut.core.annotation.Introspected
            class Paint {
                @Name("shade")
                public String getColor() { return "Brown"; }

                @GraphQLName("hue")
                @Name("tint")
                public String getTone() { return "Dark"; }
            }
            ''')

        then:
        String sdl = Files.readString(classes.resolve("META-INF/micronaut/graphql/generated/test/schema.graphqls"))
        sdl.contains("type Paint {\n  color: String\n  hue: String\n}")
        !sdl.contains("shade")
        !sdl.contains("tint")

        when: "the field is queried by the name the schema gives it"
        ApplicationContext context = ApplicationContext.builder()
            .classLoader(new URLClassLoader([classes.toUri().toURL()] as URL[], getClass().classLoader))
            .start()
        ExecutionResult result = context.getBean(GraphQL).execute("{ paint { color hue } }")

        then:
        result.errors.empty
        result.data == [paint: [color: "Brown", hue: "Dark"]]

        cleanup:
        context?.close()
    }

    /**
     * Compiles a module named test, code first.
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
     * to a directory.
     */
    private Path compile(String className, String source) {
        Path output = Files.createTempDirectory("classes")
        newJavaParser().withCloseable { parser ->
            for (JavaFileObject file : parser.generate(className, source)) {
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
        return output
    }
}
