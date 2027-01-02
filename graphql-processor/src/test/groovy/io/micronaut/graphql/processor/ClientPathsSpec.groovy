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

import spock.lang.Specification
import spock.lang.TempDir

import javax.tools.ToolProvider
import java.nio.file.Files
import java.nio.file.Path

/**
 * The schema and the documents that a client may name outside the directory of the GraphQL client
 * files. The compiler writes to the build directory of a project, by which the processor finds the
 * project directory: it finds none for classes that are compiled in memory.
 */
class ClientPathsSpec extends Specification {

    static final String SCHEMA = "type Query { title: String }"
    static final String DOCUMENT = "{ title }"

    @TempDir
    Path directory

    void "a client names a schema and a document elsewhere in the project: #description"() {
        given:
        write("project/src/main/resources/shared/service.graphqls", SCHEMA)
        write("project/src/main/resources/shared/title.graphql", DOCUMENT)
        write("project/src/main/resources/graphql-client/schema.graphqls", SCHEMA)
        write("project/src/main/resources/graphql-client/title.graphql", DOCUMENT)
        write("project/clients/schema.graphqls", SCHEMA)

        expect:
        compile(schema, document, option == null ? null : option.replace("PROJECT", directory.resolve("project").toString())) == ""

        where:
        description                                          | schema                                                     | document                                       | option
        "both beside the default directory"                  | "../shared/service.graphqls"                               | "../shared/title"                              | null
        "both beside a relative directory"                   | "../src/main/resources/shared/service.graphqls"            | "../src/main/resources/shared/title"           | "clients"
        "both beside an absolute directory of the project"   | "../src/main/resources/shared/service.graphqls"            | "../src/main/resources/shared/title"           | "PROJECT/clients"
        "a path that leaves the directory and comes back"    | "../graphql-client/schema.graphqls"                        | "../graphql-client/title"                      | null
        "a path that leaves the project and comes back"      | "../../../../../project/src/main/resources/shared/service.graphqls" | "../../../../../project/src/main/resources/shared/title" | null
    }

    void "a client names files elsewhere in a project that is reached through a symbolic link"() {
        given: "the directory of the client files by the link, and that of the classes without it"
        write("project/clients/schema.graphqls", SCHEMA)
        write("project/shared/title.graphql", DOCUMENT)
        Path link = Files.createSymbolicLink(directory.resolve("link"), directory.resolve("project"))

        expect:
        compile("schema.graphqls", "../shared/title", link.resolve("clients").toString()) == ""

        and: "not outside it"
        compile("schema.graphqls", "../../title", link.resolve("clients").toString())
            .contains("The GraphQL client document path escapes " + link + ": ../../title")
    }

    void "a client cannot name a #kind outside the project"() {
        given: "files that exist, one in a directory whose name starts with that of the project"
        write("project/src/main/resources/graphql-client/schema.graphqls", SCHEMA)
        write("project/src/main/resources/graphql-client/title.graphql", DOCUMENT)
        write("outside.graphqls", SCHEMA)
        write("project-other/title.graphql", DOCUMENT)

        when:
        String messages = compile(schema, document, null)

        then:
        messages.contains("The GraphQL client $kind path escapes " + directory.toRealPath().resolve("project") + ": " + named)

        where:
        kind       | schema                         | document                             | named
        "schema"   | "../../../../../outside.graphqls" | "title"                           | schema
        "document" | "schema.graphqls"              | "../../../../../project-other/title" | document
    }

    void "a client whose directory is outside the project cannot name a #kind outside that directory"() {
        given: "files of the project, and beside the directory"
        write("clients/schema.graphqls", SCHEMA)
        write("clients/title.graphql", DOCUMENT)
        write("project/service.graphqls", SCHEMA)
        write("title.graphql", DOCUMENT)

        when:
        String messages = compile(schema, document, directory.resolve("clients").toString())

        then:
        messages.contains("The GraphQL client $kind path escapes " + directory.resolve("clients") + ": " + named)

        where:
        kind       | schema                        | document   | named
        "schema"   | "../project/service.graphqls" | "title"    | schema
        "document" | "schema.graphqls"             | "../title" | document
    }

    private void write(String file, String content) {
        Path path = directory.resolve(file)
        Files.createDirectories(path.parent)
        Files.writeString(path, content)
    }

    /**
     * @return what the compiler reports, or an empty string if the client compiles
     */
    private String compile(String schema, String document, String option) {
        Path project = directory.resolve("project")
        write("project/src/main/java/test/TitleClient.java", """
            package test;

            import io.micronaut.graphql.client.annotation.GraphQLClient;
            import io.micronaut.graphql.client.annotation.GraphQLOperation;

            @GraphQLClient(value = "https://example.com", schema = "$schema")
            public interface TitleClient {
                @GraphQLOperation(documentName = "$document")
                String title();
            }
            """)
        Path classes = Files.createDirectories(project.resolve("build/classes"))
        List<String> arguments = ["-proc:full", "-d", classes.toString(), "-classpath", System.getProperty("java.class.path")]
        if (option != null) {
            arguments << "-A" + GraphQLClientVisitor.CLIENT_DIR_OPTION + "=" + option
        }
        arguments << project.resolve("src/main/java/test/TitleClient.java").toString()
        ByteArrayOutputStream messages = new ByteArrayOutputStream()
        int result = ToolProvider.getSystemJavaCompiler().run(null, messages, messages, arguments as String[])
        if (result == 0) {
            assert Files.exists(classes.resolve('test/TitleClient$Intercepted.class'))
            return ""
        }
        return messages.toString()
    }
}
