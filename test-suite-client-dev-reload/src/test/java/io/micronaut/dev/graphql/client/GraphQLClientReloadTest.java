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
package io.micronaut.dev.graphql.client;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.env.DevelopmentMode;
import io.micronaut.dev.tck.ReloadHarness;
import io.micronaut.dev.tck.ReloadTck;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.interceptor.PreparedOperation;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.netty.util.internal.PlatformDependent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.AnnotatedElementContext;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.io.TempDirFactory;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs an application with a declarative GraphQL client through the development runtime. The annotation processor
 * compiles the documents of the client into its classes, so a changed document has the sources compiled again, which
 * starts a new generation that sends it. The service is a stub, which answers with the document that it was sent.
 */
class GraphQLClientReloadTest {

    private static final String RELOADER = "io.micronaut.dev.graphql.client.DevelopmentGraphQLClientReloader";

    private static final String COMPILER = "io.micronaut.dev.graphql.compile.ChangedFilesCompiler";

    private static final String BOOK = """
        package example;

        @io.micronaut.serde.annotation.Serdeable
        public record Book(String title) {
        }
        """;

    /**
     * An interface that the client reads by the type name, which the annotation processor adds to the document.
     */
    private static final String BOOK_INTERFACE = """
        package example;

        import com.fasterxml.jackson.annotation.JsonTypeInfo;
        import com.fasterxml.jackson.annotation.JsonTypeName;
        import io.micronaut.serde.annotation.Serdeable;

        @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "__typename")
        @Serdeable
        public sealed interface Book {
            String title();

            @JsonTypeName("Novel")
            @Serdeable
            record Novel(String title) implements Book {
            }
        }
        """;

    private static final String CLIENT = """
        package example;

        import io.micronaut.graphql.client.annotation.GraphQLClient;
        import io.micronaut.graphql.client.annotation.GraphQLOperation;

        @GraphQLClient(value = "%s", schema = "%s")
        public interface BookClient {
            @GraphQLOperation(documentName = "book")
            Book book();
        }
        """;

    /**
     * Calls the client, as the bean of a JDK type, which the test can look up in every generation.
     */
    private static final String CALLER = """
        package example;

        @jakarta.inject.Singleton
        public class Caller implements java.util.function.Supplier<String> {
            private final BookClient client;

            public Caller(BookClient client) {
                this.client = client;
            }

            @Override
            public String get() {
                return client.book().title();
            }
        }
        """;

    private static final String SCHEMA = "type Query { book: Book } type Book { title: String subtitle: String }";

    private static final String SCHEMA_FILE = "graphql-client/schema.graphqls";

    private static final String DOCUMENT_FILE = "graphql-client/book.graphql";

    private static final String DOCUMENT = "{ book { title } }";

    private static final String CHANGED_DOCUMENT = "{ book { title: subtitle } }";

    private static final Duration RELOAD_TIMEOUT = Duration.ofSeconds(30);

    @TempDir
    Path project;

    private HttpServer service;

    @BeforeAll
    static void initializeNetty() {
        // loaded here, Netty does not keep the classes of the first generation: see GraphQLReloadTest
        PlatformDependent.hasUnsafe();
        // Parent-tier bean definitions whose static $FAILURE records a missing optional class
        // (such as $HealthResultDeserializer$Definition when micronaut-management is absent)
        // capture the call stack in Throwable.backtrace. Warming them here keeps generation one's
        // Application class off those static exception backtraces.
        try (ApplicationContext ignored = ApplicationContext.run(Map.of("micronaut.server.port", "-1"))) {
            // intentionally empty
        }
    }

    @BeforeEach
    void startService() throws IOException {
        service = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        service.createContext("/graphql", exchange -> {
            String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String title = request.contains("title: subtitle") ? "changed" : "first";
            String result = "{\"data\":{\"book\":{\"title\":\"" + title + "\"}}}";
            boolean subscription = request.contains("subscription");
            byte[] response = (subscription ? "event: next\ndata: " + result + "\n\nevent: complete\n\n" : result).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", subscription ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(200, response.length);
            try (var body = exchange.getResponseBody()) {
                body.write(response);
            }
        });
        service.start();
    }

    @AfterEach
    void stopService() {
        service.stop(0);
    }

    @Test
    void aChangedDocumentIsCompiledIntoTheClientAndRestartsTheApplication() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            startClient(harness, "schema.graphqls");
            assertEquals("first", title(harness));

            // the document alone: no source changed, so only the reloader has the development runtime compile
            int generation = harness.generation();
            harness.resource(DOCUMENT_FILE, CHANGED_DOCUMENT);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("changed", title(harness));

            // saved with a source, which the runtime compiles alone and restarts for, the document is compiled after it
            generation = harness.generation();
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            harness.source("example.Caller", CALLER.replace(".title()", ".title() + \"!\""));
            harness.reload();
            harness.runtime().awaitGeneration(generation + 2, RELOAD_TIMEOUT);
            assertEquals("first!", title(harness));

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aSchemaTheDocumentIsNotValidAgainstIsReportedUntilItIsFixed() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            startClient(harness, "schema.graphqls");
            assertEquals("first", title(harness));

            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, "type Query { book: Book } type Book { name: String }");
            harness.reload();
            await("The document does not compile", () -> harness.runtime().lastFailure().isPresent());
            assertTrue(harness.runtime().lastFailure().orElseThrow().describe().contains("is not valid against the schema of the service"));

            // the harness would fail this reload, for the last failure
            Path schema = Files.writeString(project.resolve("src/main/resources").resolve(SCHEMA_FILE), SCHEMA);
            harness.runtime().changed(Set.of(schema), Set.of());
            await("The document compiles again", () -> harness.runtime().lastFailure().isEmpty());
            assertEquals(generation, harness.generation());
            assertEquals("first", title(harness));
        }
    }

    @Test
    void aCompiledDocumentThatTheProcessorAddsTheTypeNameToIsNotStale() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        ListAppender<ILoggingEvent> compiled = attachAppender(COMPILER);
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource(SCHEMA_FILE, "type Query { book: Book } interface Book { title: String subtitle: String }"
                + " type Novel implements Book { title: String subtitle: String }");
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            startSources(harness, "schema.graphqls", CLIENT, BOOK_INTERFACE);

            // the client sends another document than the one of the file, which it was compiled with all the same
            for (String document : List.of(CHANGED_DOCUMENT, DOCUMENT)) {
                int generation = harness.generation();
                harness.resource(DOCUMENT_FILE, document);
                harness.reload();
                harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
                assertEquals(document.replace("{ book { ", "{ book { __typename "), sentDocument(harness));
                // saved again before the reloader looked at it, the document is not the one that was compiled
                awaitCompared(compiled);
            }
            assertFalse(warned(appender, "Compile the module"), "The development runtime compiled the module");
        } finally {
            detachAppender(appender);
            detachAppender(COMPILER, compiled);
        }
    }

    @Test
    void aDocumentSavedAgainWhileTheApplicationRestartsIsNotStale() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource(SCHEMA_FILE, SCHEMA);
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            saveAgainOnRestart(harness);
            startSources(harness, "schema.graphqls");
            assertEquals("first", title(harness));

            int generation = harness.generation();
            harness.resource(DOCUMENT_FILE, CHANGED_DOCUMENT);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 2, RELOAD_TIMEOUT);
            assertEquals("first", title(harness));
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertFalse(warned(appender, "Compile the module"), "The development runtime compiled the module");
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void aDocumentThatWasNotCompiledIsToldOfWhenAnotherIsSavedAgainWhileTheApplicationRestarts() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource(SCHEMA_FILE, SCHEMA);
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            harness.resource("graphql-client/second.graphql", DOCUMENT);
            // the processor reads the first document where the runtime watches it, and the second one from another
            // directory, as when the build tool compiles it
            Path resources = project.resolve("src/main/resources/graphql-client");
            Path compiled = Files.createDirectories(project.resolve("compiled/graphql-client"));
            Files.writeString(compiled.resolve("schema.graphqls"), SCHEMA);
            Files.writeString(compiled.resolve("second.graphql"), DOCUMENT);
            Files.createSymbolicLink(compiled.resolve("book.graphql"), resources.resolve("book.graphql"));
            harness.manifest("compile.java.options", "-Amicronaut.graphql.client.dir=" + compiled);
            saveAgainOnRestart(harness);
            startSources(harness, "schema.graphqls", CLIENT.replace("Book book();", """
                Book book();

                    @GraphQLOperation(documentName = "second")
                    Book second();"""));
            assertEquals("first", title(harness));

            int generation = harness.generation();
            harness.resource(DOCUMENT_FILE, CHANGED_DOCUMENT);
            harness.resource("graphql-client/second.graphql", CHANGED_DOCUMENT);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 2, RELOAD_TIMEOUT);
            assertEquals("first", title(harness));
            await("The reloader warns of the document that was not compiled", () -> warned(appender, "second.graphql"));
            assertFalse(warned(appender, "book.graphql"), "The development runtime compiled the document saved again");
        } finally {
            detachAppender(appender);
        }
    }

    /**
     * Has the start of the generation with the changed document save the first one again.
     */
    private void saveAgainOnRestart(ReloadHarness harness) {
        harness.source("example.Editor", """
            package example;

            import java.nio.file.Files;
            import java.nio.file.Path;

            @io.micronaut.context.annotation.Context
            public class Editor {
                public Editor() throws java.io.IOException {
                    Path document = Path.of("%s");
                    if (Files.readString(document).equals("%s")) {
                        Files.writeString(document, "%s");
                    }
                }
            }
            """.formatted(project.resolve("src/main/resources").resolve(DOCUMENT_FILE).toString().replace('\\', '/'), CHANGED_DOCUMENT, DOCUMENT));
    }

    @Test
    void theDirectoryOfTheCompilerOptionAndASchemaOutsideItAreFollowed() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.manifest("compile.java.options", "-Amicronaut.graphql.client.dir=src/main/resources/clients/books");
            harness.resource("clients/books/book.graphql", DOCUMENT);
            harness.resource("services/books.graphqls", SCHEMA);
            startSources(harness, "../../services/books.graphqls");
            assertEquals("first", title(harness));

            int generation = harness.generation();
            harness.resource("clients/books/book.graphql", CHANGED_DOCUMENT);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("changed", title(harness));

            harness.resource("services/books.graphqls", "type Query { book: Book } type Book { title: String }");
            harness.reload();
            await("The document does not compile", () -> harness.runtime().lastFailure().isPresent());
        }
    }

    @Test
    void theDirectoryThatASystemPropertyNamesForGroovyClientsIsFollowed() throws Exception {
        assertGroovyClientFollowsItsDocument(project, project.resolve("src/main/resources/books").toString(), "schema.graphqls", CLIENT);
    }

    @Test
    void anEmptySystemPropertyNamesTheProjectDirectoryForGroovyClients(@TempDir(factory = InWorkingDirectory.class) Path sources) throws Exception {
        // the directory of the project is the one that the application runs in, which is that of this JVM. The sources are
        // in it: a name with .. segments may lead to the document from the default directory too
        String books = Path.of("").toAbsolutePath().relativize(sources.resolve("src/main/resources/books")).toString().replace('\\', '/');
        assertFalse(books.contains(".."), books);
        assertGroovyClientFollowsItsDocument(sources, "", books + "/schema.graphqls", CLIENT.replace("\"book\"", "\"" + books + "/book\""));
    }

    private void assertGroovyClientFollowsItsDocument(Path project, String directory, String schema, String client) throws Exception {
        // groovyc has no processor options: the runtime compiles Groovy in this JVM, whose system property is read
        System.setProperty("micronaut.graphql.client.dir", directory);
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.manifest("project-dir", Path.of("").toAbsolutePath().toString());
            harness.manifest("sources.groovy", "src/main/groovy");
            harness.manifest("compile.groovy.output", "build/classes");
            harness.resource("books/schema.graphqls", SCHEMA);
            harness.resource("books/book.graphql", DOCUMENT);
            harness.property("micronaut.server.port", "-1");
            harness.source("example.Book", BOOK);
            Path sources = Files.createDirectories(project.resolve("src/main/groovy/example"));
            Files.writeString(sources.resolve("BookClient.groovy"), client.formatted(serviceUrl(), schema));
            Files.writeString(sources.resolve("Caller.groovy"), CALLER);
            harness.start();
            assertEquals("first", title(harness));
            // Groovy reads the defaults of @Client as if they were given: they would replace the configuration of the service
            assertEquals(Set.of("id", "value"), Set.copyOf(clientDefinition(harness).getAnnotation(Client.class).getValues().keySet()));

            int generation = harness.generation();
            harness.resource("books/book.graphql", CHANGED_DOCUMENT);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("changed", title(harness));
        } finally {
            System.clearProperty("micronaut.graphql.client.dir");
        }
    }

    @Test
    void aSchemaFileOfAnyExtensionThatAClientNamesIsFollowed() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource("graphql-client/service.sdl", SCHEMA);
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            startSources(harness, "service.sdl");
            assertEquals("first", title(harness));

            // a file of the same directory and extension that no client names is not one of the client
            harness.resource("graphql-client/other.sdl", "type Query { other: String }");
            harness.reload();
            assertTrue(appender.list.isEmpty(), "The reloader compiles for a file that no client names");

            harness.resource("graphql-client/service.sdl", "type Query { book: Book } type Book { name: String }");
            harness.reload();
            await("The document does not compile", () -> harness.runtime().lastFailure().isPresent());
            assertTrue(harness.runtime().lastFailure().orElseThrow().describe().contains("is not valid against the schema of the service"));
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void aDeletedSchemaFileIsNoticedWhenTheProjectIsReachedThroughALink() throws Exception {
        Path application = Files.createDirectory(project.resolve("application"));
        Path link = Files.createSymbolicLink(project.resolve("link"), application);
        try (ReloadHarness harness = ReloadHarness.inDirectory(link)) {
            harness.resource("graphql-client/service.sdl", SCHEMA);
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            startSources(harness, "service.sdl");
            assertEquals("first", title(harness));

            Path schema = link.resolve("src/main/resources/graphql-client/service.sdl");
            Files.delete(schema);
            harness.runtime().changed(Set.of(), Set.of(schema));
            await("The client has no schema", () -> harness.runtime().lastFailure().isPresent());

            Files.writeString(schema, SCHEMA);
            harness.runtime().changed(Set.of(schema), Set.of());
            await("The client has its schema again", () -> harness.runtime().lastFailure().isEmpty());
            assertEquals("first", title(harness));
        }
    }

    @Test
    void aSchemaFileThatIsALinkOutOfTheProjectIsFollowed(@TempDir Path elsewhere) throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            Path service = Files.writeString(elsewhere.resolve("service.sdl"), SCHEMA);
            Path directory = Files.createDirectories(project.resolve("src/main/resources/graphql-client"));
            Files.createSymbolicLink(directory.resolve("service.sdl"), service);
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            startSources(harness, "service.sdl");
            assertEquals("first", title(harness));

            harness.resource("graphql-client/service.sdl", "type Query { book: Book } type Book { name: String }");
            harness.reload();
            await("The document does not compile", () -> harness.runtime().lastFailure().isPresent());
        }
    }

    @Test
    void theFileThatADocumentIsALinkToIsFollowed() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource("shared/query.graphql", DOCUMENT);
            // the runtime watches the file, but not the directory that the processor reads
            Path directory = Files.createDirectories(project.resolve("clients"));
            Files.writeString(directory.resolve("schema.graphqls"), SCHEMA);
            Files.createSymbolicLink(directory.resolve("book.graphql"), project.resolve("src/main/resources/shared/query.graphql"));
            harness.manifest("compile.java.options", "-Amicronaut.graphql.client.dir=clients");
            startSources(harness, "schema.graphqls");
            assertEquals("first", title(harness));

            int generation = harness.generation();
            harness.resource("shared/query.graphql", CHANGED_DOCUMENT);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("changed", title(harness));
        }
    }

    @Test
    void theDeveloperIsToldOfTheFileThatADocumentIsALinkToWhenItWasNotCompiled() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource("shared/query.graphql", DOCUMENT);
            Path watched = Files.createDirectories(project.resolve("src/main/resources/graphql-client"));
            Files.createSymbolicLink(watched.resolve("book.graphql"), project.resolve("src/main/resources/shared/query.graphql"));
            // the processor reads another directory, as when the build tool compiles the module
            Path compiled = Files.createDirectories(project.resolve("compiled/graphql-client"));
            Files.writeString(compiled.resolve("schema.graphqls"), SCHEMA);
            Files.writeString(compiled.resolve("book.graphql"), DOCUMENT);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.client.dir=" + compiled);
            startSources(harness, "schema.graphqls");
            assertEquals("first", title(harness));

            harness.resource("shared/query.graphql", CHANGED_DOCUMENT);
            harness.reload();
            await("The reloader warns that the module must be compiled", () -> warned(appender, "shared/query.graphql"));
            assertEquals("first", title(harness));
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void theDeletionOfTheFileThatADocumentIsALinkToIsFollowed() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource("shared/query.graphql", DOCUMENT);
            // a link to a link, neither of which the runtime watches
            Path directory = Files.createDirectories(project.resolve("clients"));
            Files.writeString(directory.resolve("schema.graphqls"), SCHEMA);
            // through a linked directory, whose parent is that of the directory it leads to
            Path queries = Files.createDirectories(project.resolve("src/main/resources/shared/queries"));
            Files.createSymbolicLink(directory.resolve("alias"), queries);
            Files.createSymbolicLink(directory.resolve("query.graphql"), Path.of("alias/../query.graphql"));
            Files.createSymbolicLink(directory.resolve("book.graphql"), Path.of("query.graphql"));
            harness.manifest("compile.java.options", "-Amicronaut.graphql.client.dir=clients");
            startSources(harness, "schema.graphqls");
            assertEquals("first", title(harness));

            Path document = project.resolve("src/main/resources/shared/query.graphql");
            Files.delete(document);
            harness.runtime().changed(Set.of(), Set.of(document));
            await("The client has no document", () -> harness.runtime().lastFailure().isPresent());

            int generation = harness.generation();
            Files.writeString(document, CHANGED_DOCUMENT);
            harness.runtime().changed(Set.of(document), Set.of());
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("changed", title(harness));
        }
    }

    @Test
    void aDocumentOutsideTheDirectoryThatAnOperationNamesIsFollowed() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource(SCHEMA_FILE, SCHEMA);
            harness.resource("shared/book.graphql", DOCUMENT);
            startSources(harness, "schema.graphqls", CLIENT.replace("\"book\"", "\"../shared/book\""));
            assertEquals("first", title(harness));

            int generation = harness.generation();
            harness.resource("shared/book.graphql", CHANGED_DOCUMENT);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("changed", title(harness));
        }
    }

    @Test
    void theDeveloperIsToldOfEveryDocumentThatWasNotCompiledAndOfNoHiddenOne() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // the files are compiled from another directory than those the runtime watches, as when the build tool does
            Path compiled = Files.createDirectories(project.resolve("compiled/graphql-client"));
            Files.writeString(compiled.resolve("schema.graphqls"), SCHEMA);
            Files.writeString(compiled.resolve("book.graphql"), DOCUMENT);
            Files.writeString(compiled.resolve("second.graphql"), DOCUMENT);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.client.dir=" + compiled);
            // a second resource root, of another kind: a change of files in both reaches the reloader in two parts, and
            // the second part while the compilation that the first asked for waits for the runtime
            Path other = Files.createDirectories(project.resolve("src/main/other/graphql-client"));
            harness.manifest("resources.other", other.getParent().toString());
            Path second = Files.writeString(other.resolve("second.graphql"), DOCUMENT);
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            // the processor reads book.graphql, not this one
            harness.resource("graphql-client/book.gql", DOCUMENT);
            startSources(harness, "schema.graphqls", CLIENT.replace("Book book();", """
                Book book();

                    @GraphQLOperation(documentName = "second")
                    Book second();"""));
            assertEquals("first", title(harness));

            Path resources = project.resolve("src/main/resources/graphql-client");
            Path document = Files.writeString(resources.resolve("book.graphql"), CHANGED_DOCUMENT);
            Path hidden = Files.writeString(resources.resolve("book.gql"), CHANGED_DOCUMENT);
            Files.writeString(second, CHANGED_DOCUMENT);
            harness.runtime().changed(Set.of(document, hidden, second), Set.of());
            await("The reloader warns of both documents", () -> warned(appender, "book.graphql") && warned(appender, "second.graphql"));
            assertFalse(warned(appender, "book.gql"), "The reloader warns of a document that another hides");

            // changed alone, the hidden one is compiled for, as it may be the one read next, but there is nothing to warn of
            appender.list.clear();
            Files.writeString(document, DOCUMENT);
            harness.runtime().changed(Set.of(document), Set.of());
            Files.writeString(hidden, DOCUMENT + " ");
            harness.runtime().changed(Set.of(hidden), Set.of());
            Files.writeString(second, CHANGED_DOCUMENT + " ");
            harness.runtime().changed(Set.of(second), Set.of());
            await("The reloader warns of the last document", () -> warned(appender, "second.graphql"));
            assertFalse(warned(appender, "book.gql"), "The reloader warns of a document that another hides");
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void theDeveloperIsToldToCompileTheModuleWhenTheDevelopmentRuntimeDoesNot() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // the processor reads the files from another directory than the one the runtime watches, as when the build
            // tool compiles the module: compiling the sources again changes no class
            Path compiled = Files.createDirectories(project.resolve("compiled/graphql-client"));
            Files.writeString(compiled.resolve("schema.graphqls"), SCHEMA);
            Files.writeString(compiled.resolve("book.graphql"), DOCUMENT);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.client.dir=" + compiled);
            startClient(harness, "schema.graphqls");
            assertEquals("first", title(harness));

            int generation = harness.generation();
            harness.resource(DOCUMENT_FILE, CHANGED_DOCUMENT);
            harness.reload();
            await("The reloader warns that the module must be compiled", () -> warned(appender, "Compile the module with the build tool"));
            assertEquals(generation, harness.generation());
            assertEquals("first", title(harness));
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void theDeveloperIsToldOfASchemaThatTheDocumentsWereNotValidatedAgainst() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // the processor reads the files from another directory than the one the runtime watches, as when the build
            // tool compiles the module
            Path compiled = Files.createDirectories(project.resolve("compiled/graphql-client"));
            Files.writeString(compiled.resolve("schema.graphqls"), SCHEMA);
            Files.writeString(compiled.resolve("book.graphql"), DOCUMENT);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.client.dir=" + compiled);
            // by the default name, which the interface does not give
            harness.resource(SCHEMA_FILE, SCHEMA);
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            startSources(harness, "", CLIENT.replace(", schema = \"%s\"", ""));
            assertEquals("first", title(harness));

            // the field that the document selects is gone
            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, "type Query { book: Book } type Book { name: String }");
            harness.reload();
            await("The reloader warns that the module must be compiled", () -> warned(appender, "Compile the module with the build tool"));
            assertTrue(warned(appender, SCHEMA_FILE), "The reloader names the schema");

            // as it was compiled again, the schema is no reason to compile the module
            appender.list.clear();
            harness.resource(SCHEMA_FILE, SCHEMA);
            harness.reload();
            harness.resource(DOCUMENT_FILE, CHANGED_DOCUMENT);
            harness.reload();
            await("The reloader warns of the document", () -> warned(appender, DOCUMENT_FILE));
            assertFalse(warned(appender, SCHEMA_FILE), "The reloader warns of the schema that the client was compiled with");
            assertEquals(generation, harness.generation());
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void aSchemaOfSeveralFilesThatWasCompiledIsNotStale() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        ListAppender<ILoggingEvent> compiler = attachAppender(COMPILER);
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource("graphql-client/service/query.graphqls", "type Query { book: Book }");
            harness.resource("graphql-client/service/book.graphqls", "type Book { title: String }");
            harness.resource(DOCUMENT_FILE, DOCUMENT);
            startSources(harness, "service");
            assertEquals("first", title(harness));

            int generation = harness.generation();
            harness.resource("graphql-client/service/book.graphqls", "type Book { title: String subtitle: String }");
            harness.reload();
            awaitCompared(compiler);
            harness.resource(DOCUMENT_FILE, CHANGED_DOCUMENT);
            harness.reload();
            awaitCompared(compiler);
            // the client records the schema that it was compiled with, so each change restarts the application
            assertEquals(generation + 2, harness.generation());
            assertEquals("changed", title(harness));
            assertFalse(warned(appender, "Compile the module"), "The development runtime compiled the module");
        } finally {
            detachAppender(appender);
            detachAppender(COMPILER, compiler);
        }
    }

    @Test
    void theSchemaOfAClientIsNotComparedWithTheOneThatAClientOfAnotherModuleNamesAlike() throws Exception {
        // the client of another module, whose schema has the same name and other content
        Path other = Files.createDirectories(project.resolve("other"));
        try (ReloadHarness harness = ReloadHarness.inDirectory(other)) {
            harness.resource(SCHEMA_FILE, "type Query { other: String }");
            harness.source("example.other.OtherClient", """
                package example.other;

                import io.micronaut.graphql.client.annotation.GraphQLClient;
                import io.micronaut.graphql.client.annotation.GraphQLOperation;

                @GraphQLClient("http://localhost")
                public interface OtherClient {
                    @GraphQLOperation("{ other }")
                    String other();
                }
                """);
            harness.start();
        }
        Files.move(other.resolve("build/classes"), other.resolve("compiled"));
        // that of the harness: an application has one
        Files.delete(other.resolve("src/main/resources/application.properties"));
        Path application = Files.createDirectories(project.resolve("application"));
        ListAppender<ILoggingEvent> appender = attachAppender();
        ListAppender<ILoggingEvent> compiler = attachAppender(COMPILER);
        try (ReloadHarness harness = ReloadHarness.inDirectory(application)) {
            harness.manifest("reloadable", "build/classes," + other.resolve("compiled"));
            harness.manifest("resources.other", other.resolve("src/main/resources").toString());
            startClient(harness, "schema.graphqls");
            assertEquals(2, harness.context().getBeanDefinitions(Qualifiers.<Object>byStereotype(GraphQLClient.class)).size());

            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, "type Query { book: Book } type Book { title: String }");
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            awaitCompared(compiler);
            assertFalse(warned(appender, "Compile the module"), "The development runtime compiled the module of the schema");

            // that of the other module, which the development runtime does not compile
            Path schema = Files.writeString(other.resolve("src/main/resources").resolve(SCHEMA_FILE), "type Query { another: String }");
            harness.runtime().changed(Set.of(schema), Set.of());
            await("The reloader warns of the other schema", () -> warned(appender, "Compile the module with the build tool"));
        } finally {
            detachAppender(appender);
            detachAppender(COMPILER, compiler);
        }
    }

    @Test
    void aDocumentThatWasNotCompiledIsToldOfOnceASourceThatDidNotCompileIsFixed() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            Path compiled = Files.createDirectories(project.resolve("compiled/graphql-client"));
            Files.writeString(compiled.resolve("schema.graphqls"), SCHEMA);
            Files.writeString(compiled.resolve("book.graphql"), DOCUMENT);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.client.dir=" + compiled);
            startClient(harness, "schema.graphqls");
            assertEquals("first", title(harness));

            // the edit of the source is undone: no class changed, so the application goes on
            int generation = harness.generation();
            changeDocumentWhileASourceDoesNotCompile(harness, CHANGED_DOCUMENT);
            assertFalse(warned(appender, "book.graphql"), "The reloader warns before the sources compile");
            changeCaller(harness, CALLER);
            await("The reloader warns of the document", () -> warned(appender, "book.graphql"));
            assertEquals(generation, harness.generation());

            // the source is changed: the application restarts, with another reloader
            appender.list.clear();
            changeDocumentWhileASourceDoesNotCompile(harness, CHANGED_DOCUMENT + " ");
            assertFalse(warned(appender, "book.graphql"), "The reloader warns before the sources compile");
            changeCaller(harness, CALLER.replace(".title()", ".title() + \"!\""));
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            await("The reloader warns of the document", () -> warned(appender, "book.graphql"));
            assertEquals("first!", title(harness));
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void theConfigurationOfAClientThatWasUsedRestartsTheApplication() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("micronaut.server.port", "-1");
            harness.resource(SCHEMA_FILE, SCHEMA + " type Subscription { book: Book }");
            harness.resource(DOCUMENT_FILE, "subscription " + DOCUMENT);
            harness.source("example.Book", BOOK);
            harness.source("example.BookClient", CLIENT.formatted(serviceUrl(), "schema.graphqls")
                .replace("schema =", "subscriptionTransport = GraphQLClient.SubscriptionTransport.SSE, schema =")
                .replace("Book book()", "org.reactivestreams.Publisher<Book> book()"));
            harness.source("example.Caller", CALLER.replace("client.book()", "reactor.core.publisher.Flux.from(client.book()).blockFirst()"));
            harness.start();
            assertEquals("first", title(harness));

            // the transport of the client copied the maximum when the client was first used: nothing else changes here
            int generation = harness.generation();
            harness.resource("application.properties", "micronaut.server.port=-1\ngraphql.client.max-event-size=10\n");
            harness.reload();
            assertEquals(generation + 1, harness.generation());
            RuntimeException refused = assertThrows(RuntimeException.class, () -> title(harness));
            assertTrue(refused.getMessage().contains("10 bytes"), refused.getMessage());
        }
    }

    @Test
    void theReloaderExistsInTheDevelopmentRuntimeOnly() throws Exception {
        for (boolean developmentMode : new boolean[] {false, true}) {
            try (ApplicationContext context = ApplicationContext.run(Map.of(DevelopmentMode.PROPERTY, developmentMode))) {
                assertFalse(context.containsBean(Class.forName(RELOADER)));
            }
        }
    }

    /**
     * Leaves the runtime with a failure of the compilation that the reloader asked for, for a source that has nothing to
     * do with the document.
     */
    private void changeDocumentWhileASourceDoesNotCompile(ReloadHarness harness, String content) throws Exception {
        changeCaller(harness, CALLER.replace("return", "retrun"));
        await("The source does not compile", () -> harness.runtime().lastFailure().isPresent());
        Object failure = harness.runtime().lastFailure().orElseThrow();
        Path document = Files.writeString(project.resolve("src/main/resources").resolve(DOCUMENT_FILE), content);
        harness.runtime().changed(Set.of(document), Set.of());
        await("The sources do not compile for the document", () -> harness.runtime().lastFailure().filter(last -> last != failure).isPresent());
    }

    /**
     * Changes a source without the harness, which would fail the reload for the last failure.
     */
    private void changeCaller(ReloadHarness harness, String content) throws IOException {
        harness.runtime().changed(Set.of(Files.writeString(project.resolve("src/main/java/example/Caller.java"), content)), Set.of());
    }

    private void startClient(ReloadHarness harness, String schema) {
        harness.resource(SCHEMA_FILE, SCHEMA);
        harness.resource(DOCUMENT_FILE, DOCUMENT);
        startSources(harness, schema);
    }

    private void startSources(ReloadHarness harness, String schema) {
        startSources(harness, schema, CLIENT);
    }

    private void startSources(ReloadHarness harness, String schema, String client) {
        startSources(harness, schema, client, BOOK);
    }

    private void startSources(ReloadHarness harness, String schema, String client, String book) {
        harness.property("micronaut.server.port", "-1");
        harness.source("example.Book", book);
        harness.source("example.BookClient", client.formatted(serviceUrl(), schema));
        harness.source("example.Caller", CALLER);
        harness.start();
    }

    private String serviceUrl() {
        return "http://localhost:" + service.getAddress().getPort();
    }

    private static String title(ReloadHarness harness) {
        return (String) harness.context().getBean(Supplier.class).get();
    }

    /**
     * The document that the client sends. The client is not called for it: the threads of this test do not have the class
     * loader of the application as their context class loader, with which the subtypes of an interface are looked for.
     */
    private static String sentDocument(ReloadHarness harness) {
        return clientDefinition(harness).getExecutableMethods().iterator().next()
            .stringValue(PreparedOperation.class, "document").orElseThrow();
    }

    private static BeanDefinition<Object> clientDefinition(ReloadHarness harness) {
        return harness.context().getBeanDefinitions(Qualifiers.<Object>byStereotype(GraphQLClient.class)).iterator().next();
    }

    private static ListAppender<ILoggingEvent> attachAppender() {
        return attachAppender(RELOADER);
    }

    private static ListAppender<ILoggingEvent> attachAppender(String logger) {
        // written by the thread that compiles the files, and read by the test
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.list = new CopyOnWriteArrayList<>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(logger)).addAppender(appender);
        return appender;
    }

    private static void detachAppender(ListAppender<ILoggingEvent> appender) {
        detachAppender(RELOADER, appender);
    }

    private static void detachAppender(String logger, ListAppender<ILoggingEvent> appender) {
        ((Logger) LoggerFactory.getLogger(logger)).detachAppender(appender);
    }

    private static boolean warned(ListAppender<ILoggingEvent> appender, String message) {
        return appender.list.stream().anyMatch(event -> event.getLevel() == Level.WARN && event.getFormattedMessage().contains(message));
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + RELOAD_TIMEOUT.toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, what + " within " + RELOAD_TIMEOUT);
            Thread.sleep(20);
        }
    }

    /**
     * Waits until the reloader looked whether the changed files are those that the clients were compiled with.
     */
    private static void awaitCompared(ListAppender<ILoggingEvent> compiler) throws InterruptedException {
        await("The reloader looked at the changed files", () -> compiler.list.stream()
            .anyMatch(event -> event.getFormattedMessage().startsWith("The application was compiled")));
        compiler.list.clear();
    }

    /**
     * Creates a temporary directory in the build directory of this module, which the tests run in.
     */
    static final class InWorkingDirectory implements TempDirFactory {

        @Override
        public Path createTempDirectory(AnnotatedElementContext element, ExtensionContext context) throws IOException {
            return Files.createTempDirectory(Files.createDirectories(Path.of("build", "tmp").toAbsolutePath()), "junit-");
        }
    }
}
