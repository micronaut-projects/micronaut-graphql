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
package io.micronaut.dev.graphql;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import graphql.GraphQL;
import graphql.schema.DataFetcher;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.RuntimeBeanDefinition;
import io.micronaut.context.env.DevelopmentMode;
import io.micronaut.core.type.Argument;
import io.micronaut.dev.tck.ReloadHarness;
import io.micronaut.dev.tck.ReloadTck;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.json.JsonMapper;
import io.micronaut.runtime.server.EmbeddedServer;
import io.netty.util.internal.PlatformDependent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs a GraphQL application through the development runtime. A changed schema file under {@code src/main/resources}
 * that the application parses and a change of the configuration under {@code graphql} are applied in place, by recreating the {@code GraphQL} bean,
 * and a change of the GraphiQL page by recreating the GraphiQL controller; a changed data fetcher starts a new
 * generation, which answers with the new data. GraphQL over WebSocket follows both: an open connection runs its next
 * operation on the recreated bean, and a restart closes it for the client to connect again. A changed schema file that
 * the annotation processor compiled with {@code @GraphQLApi} classes has the sources compiled again, which starts a new
 * generation. Nothing of GraphQL keeps a retired generation reachable.
 */
class GraphQLReloadTest {

    private static final String RELOADER = "io.micronaut.dev.graphql.DevelopmentGraphQLReloader";

    private static final String COMPILER = "io.micronaut.dev.graphql.compile.ChangedFilesCompiler";

    private static final String PROPERTIES = """
        micronaut.server.port=-1
        graphql.graphiql.enabled=true
        graphql.graphiql.page-title=%s
        graphql.graphql-ws.enabled=true
        graphql.greeting.text=%s
        """;

    private static final String FETCHER = """
        package example;

        @jakarta.inject.Singleton
        public class HelloFetcher implements graphql.schema.DataFetcher<String> {
            @Override
            public String get(graphql.schema.DataFetchingEnvironment environment) {
                return "%s";
            }
        }
        """;

    private static final String FACTORY = """
        package example;

        import graphql.GraphQL;
        import graphql.schema.idl.RuntimeWiring;
        import graphql.schema.idl.SchemaGenerator;
        import graphql.schema.idl.SchemaParser;
        import io.micronaut.context.annotation.Factory;
        import io.micronaut.core.io.ResourceResolver;
        import jakarta.inject.Singleton;

        import java.io.InputStreamReader;
        import java.io.Reader;
        import java.nio.charset.StandardCharsets;

        @Factory
        public class GraphQLFactory {
            @Singleton
            public GraphQL graphQL(ResourceResolver resourceResolver, HelloFetcher hello, GreetingConfiguration configuration) throws java.io.IOException {
                // read once, as the GraphQL bean is built: the configuration bean is bound again in place, the GraphQL bean is not
                String greeting = configuration.getText();
                try (Reader schema = new InputStreamReader(resourceResolver.getResourceAsStream("classpath:graphql/schema.graphqls").orElseThrow(), StandardCharsets.UTF_8)) {
                    RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                        .type("Query", type -> type
                            .defaultDataFetcher(environment -> environment.getField().getName())
                            .dataFetcher("hello", hello)
                            .dataFetcher("greeting", environment -> greeting))
                        .build();
                    return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(schema), wiring)).build();
                }
            }
        }
        """;

    private static final String GREETING_CONFIGURATION = """
        package example;

        @io.micronaut.context.annotation.ConfigurationProperties("graphql.greeting")
        public class GreetingConfiguration {
            private String text = "hi";

            public String getText() {
                return text;
            }

            public void setText(String text) {
                this.text = text;
            }
        }
        """;

    /**
     * Builds the {@code GraphQL} bean from the data fetcher named {@code extra} if one is defined. It looks it up
     * rather than receiving it, so that only the development reloader, watching the data fetcher definitions, has the
     * {@code GraphQL} bean built again when one is registered.
     */
    private static final String LOOKUP_FACTORY = """
        package example;

        import graphql.GraphQL;
        import graphql.schema.DataFetcher;
        import graphql.schema.idl.RuntimeWiring;
        import graphql.schema.idl.SchemaGenerator;
        import graphql.schema.idl.SchemaParser;
        import io.micronaut.context.BeanContext;
        import io.micronaut.context.annotation.Factory;
        import io.micronaut.inject.qualifiers.Qualifiers;
        import jakarta.inject.Singleton;

        @Factory
        public class GraphQLFactory {
            @Singleton
            public GraphQL graphQL(BeanContext beanContext) {
                DataFetcher<?> extra = beanContext.findBean(DataFetcher.class, Qualifiers.byName("extra"))
                    .orElse(environment -> "none");
                RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                    .type("Query", type -> type.dataFetcher("extra", extra))
                    .build();
                return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { extra: String }"), wiring)).build();
            }
        }
        """;

    /**
     * Defines the schema as a bean of its own, with a subscription that goes on until it is cancelled.
     */
    private static final String TICKS_FACTORY = """
        package example;

        import graphql.GraphQL;
        import graphql.schema.GraphQLSchema;
        import graphql.schema.idl.RuntimeWiring;
        import graphql.schema.idl.SchemaGenerator;
        import graphql.schema.idl.SchemaParser;
        import io.micronaut.context.annotation.Factory;
        import io.micronaut.core.io.ResourceResolver;
        import jakarta.inject.Singleton;
        import reactor.core.publisher.Flux;

        import java.io.IOException;
        import java.io.InputStreamReader;
        import java.io.Reader;
        import java.nio.charset.StandardCharsets;
        import java.time.Duration;

        @Factory
        public class GraphQLFactory {
            @Singleton
            public GraphQLSchema schema(ResourceResolver resourceResolver) throws IOException {
                try (Reader schema = new InputStreamReader(resourceResolver.getResourceAsStream("classpath:graphql/schema.graphqls").orElseThrow(), StandardCharsets.UTF_8)) {
                    RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                        .type("Query", type -> type.defaultDataFetcher(environment -> environment.getField().getName()))
                        .type("Subscription", type -> type.dataFetcher("ticks", environment ->
                            Flux.interval(Duration.ofMillis(50)).onBackpressureDrop().map(tick -> java.util.Map.of("ticks", tick))))
                        .build();
                    return new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse(schema), wiring);
                }
            }

            @Singleton
            public GraphQL graphQL(GraphQLSchema schema) {
                return GraphQL.newGraphQL(schema).build();
            }
        }
        """;

    /**
     * Uses the schema of each operation, which it looks up.
     */
    private static final String SCHEMA_INTERCEPTOR = """
        package example;

        import graphql.ExecutionResult;
        import graphql.schema.GraphQLSchema;
        import io.micronaut.context.BeanProvider;
        import io.micronaut.graphql.GraphQLInterceptor;
        import io.micronaut.graphql.GraphQLRequest;
        import jakarta.inject.Singleton;

        import java.util.concurrent.CompletionStage;

        @Singleton
        public class SchemaInterceptor implements GraphQLInterceptor {
            private final BeanProvider<GraphQLSchema> schema;

            public SchemaInterceptor(BeanProvider<GraphQLSchema> schema) {
                this.schema = schema;
            }

            @Override
            public CompletionStage<ExecutionResult> intercept(GraphQLRequest request, Chain chain) {
                String fields = String.valueOf(schema.get().getQueryType().getFieldDefinitions().size());
                return chain.proceed(request).thenApply(result -> result.transform(builder -> builder.addExtension("fields", fields)));
            }
        }
        """;

    private static final String BOOK = """
        package example;

        @io.micronaut.serde.annotation.Serdeable
        public record Book(String title, int pages) {
        }
        """;

    private static final String BOOK_API = """
        package example;

        import io.micronaut.graphql.annotation.GraphQLApi;
        import io.micronaut.graphql.annotation.Query;

        @GraphQLApi
        public class BookApi {
            @Query
            public Book book() {
                return new Book("%s", 42);
            }
        }
        """;

    private static final String BOOK_SCHEMA = "type Query { book: Book } type Book { title: String }";

    private static final String BOOK_SCHEMA_WITH_PAGES = "type Query { book: Book } type Book { title: String pages: Int }";

    private static final String SCHEMA_FILE = "graphql/schema.graphqls";

    private static final Duration RELOAD_TIMEOUT = Duration.ofSeconds(30);

    private final HttpClient client = HttpClient.newHttpClient();

    @TempDir
    Path project;

    @BeforeAll
    static void initializeNetty() {
        // Netty records why it cannot use Unsafe in a static exception, whose stack trace holds the classes on the
        // stack when Netty is first loaded. Loaded first by the application's main method, that is generation one's
        // Application class, which Netty would keep reachable for the life of the process: loaded here, it is this test
        PlatformDependent.hasUnsafe();
    }

    @Test
    void graphQLFollowsAReloadAndLeavesNoRetiredGenerationReachable() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("micronaut.server.port", "-1")
                .property("graphql.graphiql.enabled", "true")
                .property("graphql.graphiql.page-title", "Before")
                .property("graphql.graphql-ws.enabled", "true")
                .property("graphql.greeting.text", "hi");
            // the schema is under the configuration root, src/main/resources, whose other files the development runtime
            // reports to resource watches too
            harness.resource("graphql/schema.graphqls", "type Query { hello: String greeting: String }");
            harness.source("example.HelloFetcher", FETCHER.formatted("one"));
            harness.source("example.GreetingConfiguration", GREETING_CONFIGURATION);
            harness.source("example.GraphQLFactory", FACTORY);
            harness.start();
            assertReloaderPresent(harness.context());

            assertEquals("{\"data\":{\"hello\":\"one\",\"greeting\":\"hi\"}}", query(harness, "{ hello greeting }"));
            assertTrue(graphiql(harness).contains("<title>Before</title>"));
            GraphQLWs ws = GraphQLWs.connect(client, uri(harness, "/graphql-ws"));
            assertTrue(ws.execute("1", "{ hello }").contains("\"hello\":\"one\""));

            // the schema file gains a field: the GraphQL bean is built again from it, in the same generation
            int generation = harness.generation();
            harness.resource("graphql/schema.graphqls", "type Query { hello: String greeting: String added: String }");
            harness.reload();
            assertEquals(generation, harness.generation());
            assertEquals("{\"data\":{\"hello\":\"one\",\"added\":\"added\"}}", query(harness, "{ hello added }"));
            // an open GraphQL over WebSocket connection runs its next operation on the new schema
            assertTrue(ws.execute("2", "{ added }").contains("\"added\":\"added\""));

            // configuration under graphql that the application builds the GraphQL bean from, through a configuration bean
            // bound again in place: the GraphQL bean is built again from it, in the same generation
            harness.resource("application.properties", PROPERTIES.formatted("Before", "hello"));
            harness.reload();
            assertEquals(generation, harness.generation());
            assertEquals("{\"data\":{\"greeting\":\"hello\"}}", query(harness, "{ greeting }"));
            assertTrue(ws.execute("3", "{ greeting }").contains("\"greeting\":\"hello\""));

            // the GraphiQL controller renders its page once: it is created again, in the same generation, and the
            // development router serves the next request from the new one
            harness.resource("application.properties", PROPERTIES.formatted("After", "hello"));
            harness.reload();
            assertEquals(generation, harness.generation());
            assertTrue(graphiql(harness).contains("<title>After</title>"));
            assertEquals("{\"data\":{\"added\":\"added\",\"greeting\":\"hello\"}}", query(harness, "{ added greeting }"));
            // the GraphQL over WebSocket connection stays open
            assertTrue(ws.execute("4", "{ hello }").contains("\"hello\":\"one\""));

            // the GraphQL and GraphiQL endpoints move: their controllers are created again, in the same generation, and
            // the development router routes them at the new paths
            harness.resource("application.properties", PROPERTIES.formatted("After", "hello") + "graphql.path=/gql\ngraphql.graphiql.path=/giql\n");
            harness.reload();
            assertEquals(generation, harness.generation());
            assertEquals("{\"data\":{\"greeting\":\"hello\"}}", query(harness, "/gql", "{ greeting }"));
            String page = get(harness, "/giql", 200);
            assertTrue(page.contains("'/giql'") && page.contains("'/gql'"), "The GraphiQL page names the new paths");
            get(harness, "/graphiql", 404);
            assertEquals(404, post(harness, "/graphql", "{ greeting }").statusCode());
            assertTrue(ws.execute("5", "{ greeting }").contains("\"greeting\":\"hello\""));

            // and move back
            harness.resource("application.properties", PROPERTIES.formatted("After", "hello"));
            harness.reload();
            assertEquals(generation, harness.generation());
            assertTrue(graphiql(harness).contains("'/graphql'"));
            assertEquals(404, post(harness, "/gql", "{ greeting }").statusCode());

            // the data fetcher changes: a new generation answers with the new data
            harness.source("example.HelloFetcher", FETCHER.formatted("two"));
            harness.reload();
            assertTrue(harness.generation() > generation);
            assertReloaderPresent(harness.context());
            assertEquals("{\"data\":{\"hello\":\"two\",\"added\":\"added\"}}", query(harness, "{ hello added }"));
            assertTrue(ws.awaitClosed(), "The WebSocket connection to the retired generation is closed");
            GraphQLWs reconnected = GraphQLWs.connect(client, uri(harness, "/graphql-ws"));
            assertTrue(reconnected.execute("1", "{ hello }").contains("\"hello\":\"two\""));
            reconnected.close();

            // neither the GraphQL bean, the endpoints nor the development-only reloader keep a retired generation reachable
            releaseCoreResidual(harness.context());
            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void enablingGraphQLRestartsTheApplicationAndTheEndpointServesAQuery() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("micronaut.server.port", "-1")
                .property("graphql.enabled", "false");
            harness.resource("graphql/schema.graphqls", "type Query { hello: String greeting: String }");
            harness.source("example.HelloFetcher", FETCHER.formatted("one"));
            harness.source("example.GreetingConfiguration", GREETING_CONFIGURATION);
            harness.source("example.GraphQLFactory", FACTORY);
            harness.start();
            // the reloader exists while GraphQL is disabled, to ask for the restart that enables it
            assertReloaderPresent(harness.context());
            assertEquals(404, post(harness, "/graphql", "{ hello }").statusCode());

            // only a new context has the route: enabling GraphQL restarts the application, which then serves it
            int generation = harness.generation();
            harness.resource("application.properties", "micronaut.server.port=-1\ngraphql.enabled=true\n");
            harness.reload();
            assertTrue(harness.generation() > generation, "Enabling GraphQL starts a new generation");
            assertEquals("{\"data\":{\"hello\":\"one\"}}", query(harness, "{ hello }"));
        }
    }

    @Test
    void aDataFetcherDefinitionRegisteredInPlaceRebuildsTheGraphQLBeanInTheSameGeneration() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("micronaut.server.port", "-1");
            harness.source("example.GraphQLFactory", LOOKUP_FACTORY);
            harness.start();
            assertEquals("{\"data\":{\"extra\":\"none\"}}", query(harness, "{ extra }"));
            GraphQL before = harness.context().getBean(GraphQL.class);

            // a data fetcher definition registered in place, without a reload: the watch of the data fetcher definitions
            // has the GraphQL bean built again, in the same generation, and the next query runs the new fetcher
            int generation = harness.generation();
            DataFetcher<String> extra = environment -> "extra";
            harness.context().registerBeanDefinition(RuntimeBeanDefinition.builder(DataFetcher.class, () -> extra).named("extra").build());
            assertEquals(generation, harness.generation());
            assertNotSame(before, harness.context().getBean(GraphQL.class), "The GraphQL bean is built again");
            assertEquals("{\"data\":{\"extra\":\"extra\"}}", query(harness, "{ extra }"));
        }
    }

    @Test
    void aGraphQLSingletonRegisteredAtRuntimeIsKeptOnASchemaChangeAndTheDeveloperIsToldToRestart() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("micronaut.server.port", "-1");
            harness.resource("graphql/schema.graphqls", "type Query { hello: String }");
            harness.start();
            // a singleton registered at runtime: its definition can only hand back the instance it was given, so the
            // context cannot build it again from the changed schema
            GraphQL registered = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(
                new SchemaParser().parse("type Query { hello: String }"),
                RuntimeWiring.newRuntimeWiring().build())).build();
            harness.context().registerSingleton(GraphQL.class, registered);

            int generation = harness.generation();
            harness.resource("graphql/schema.graphqls", "type Query { hello: String added: String }");
            harness.reload();
            assertEquals(generation, harness.generation());
            assertSame(registered, harness.context().getBean(GraphQL.class), "The runtime singleton is kept");
            // a resource watch cannot ask the development runtime for a restart: the developer is told to restart
            assertTrue(warned(appender, "until the application restarts"), "The reloader warns that the kept GraphQL bean needs a restart");
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void aSchemaFileCompiledWithGraphQLApiClassesIsCompiledAgainAndRestartsTheApplication() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            startBooks(harness);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));

            // the schema file alone: no source changed, so only the reloader has the development runtime compile
            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA_WITH_PAGES);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));

            // saved with a source, the schema file is compiled with it: the restart that follows is the only one
            generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA);
            harness.source("example.BookApi", BOOK_API.formatted("two"));
            harness.reload();
            assertEquals("{\"data\":{\"book\":{\"title\":\"two\"}}}", query(harness, "{ book { title } }"));
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertEquals(generation + 1, harness.generation());

            releaseCoreResidual(harness.context());
            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aSchemaFileSavedWithAClassThatIsNoResolverIsCompiledAfterTheRestart() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.source("example.Other", "package example; public class Other { }");
            startBooks(harness);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            // the runtime compiles the class alone, not the resolvers that the schema file is compiled with, and restarts
            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA_WITH_PAGES);
            harness.source("example.Other", "package example; public class Other { public int value; }");
            harness.reload();
            harness.runtime().awaitGeneration(generation + 2, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
        }
    }

    @Test
    void aSchemaFileThatDoesNotCompileIsReportedUntilItIsFixed() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            startBooks(harness);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));
            GraphQL served = harness.context().getBean(GraphQL.class);

            // the development runtime answers requests with the failure, as it does for a source that does not compile
            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, "type Query { book: Book } type Book { title: Missing }");
            harness.reload();
            await("The schema file does not compile", () -> harness.runtime().lastFailure().isPresent());
            assertTrue(harness.runtime().lastFailure().orElseThrow().describe().contains("The field type 'Missing' is not present"));
            assertEquals(503, post(harness, "/graphql", "{ book { title } }").statusCode());

            // the edit is undone: the schema is the one the classes were compiled with, which are compiled again all the
            // same, for the failure to be cleared, and the application serves again without a restart. The harness would
            // fail this reload, for the last failure
            Path schema = Files.writeString(project.toRealPath().resolve("src/main/resources").resolve(SCHEMA_FILE), BOOK_SCHEMA);
            harness.runtime().changed(Set.of(schema), Set.of());
            await("The schema file compiles again", () -> harness.runtime().lastFailure().isEmpty());
            assertEquals(generation, harness.generation());
            assertSame(served, harness.context().getBean(GraphQL.class));
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));
        }
    }

    @Test
    void theFirstSchemaFileOfACodeFirstModuleIsCompiledIntoTheApplication() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("micronaut.server.port", "-1");
            harness.source("example.Book", BOOK);
            harness.source("example.BookApi", BOOK_API.formatted("one"));
            harness.start();
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));

            // the schema is derived from the classes: a changed class restarts the application, once
            int generation = harness.generation();
            harness.source("example.BookApi", BOOK_API.formatted("two"));
            harness.reload();
            assertEquals("{\"data\":{\"book\":{\"title\":\"two\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertEquals(generation + 1, harness.generation());

            // the module gets a schema file, which defines its schema from then on
            generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"two\"}}}", query(harness, "{ book { title } }"));
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));

            // and loses it: the schema is derived from the classes again
            generation = harness.generation();
            Path schema = project.resolve("src/main/resources").resolve(SCHEMA_FILE);
            Files.delete(schema);
            harness.runtime().changed(Set.of(), Set.of(schema));
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"two\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertFalse(warned(appender, "Compile the module"), "The development runtime compiled the module");
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void aSchemaFileThatAClientIsValidatedAgainstTooRestartsTheApplicationOnce() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.source("example.TitleClient", """
                package example;

                import io.micronaut.graphql.client.annotation.GraphQLClient;
                import io.micronaut.graphql.client.annotation.GraphQLOperation;

                @GraphQLClient(value = "http://localhost", schema = "../graphql/schema.graphqls")
                public interface TitleClient {
                    @GraphQLOperation("{ book { title } }")
                    io.micronaut.json.tree.JsonNode book();
                }
                """);
            startBooks(harness);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            // the reloader of the server and that of the client both have the development runtime compile
            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA_WITH_PAGES);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertEquals(generation + 1, harness.generation());
        }
    }

    @Test
    void theDeveloperIsToldToCompileTheModuleWhenTheDevelopmentRuntimeDoesNot() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // the processor reads the schema files from another directory than the one the runtime watches, as when the
            // build tool compiles the module: compiling the sources again changes no class
            Path compiled = Files.createDirectories(project.resolve("compiled/src/main/resources/graphql"));
            Files.writeString(compiled.resolve("schema.graphqls"), BOOK_SCHEMA);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.schema.dir=" + compiled);
            startBooks(harness);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA_WITH_PAGES);
            harness.reload();
            await("The reloader warns that the module must be compiled", () -> warned(appender, "Compile the module with the build tool"));
            assertEquals(generation, harness.generation());
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            // configuration the GraphQL bean is built from changes meanwhile: the bean could not be created, as it checks
            // that the schema file is the one that was compiled, so the one that serves is kept
            GraphQL served = harness.context().getBean(GraphQL.class);
            harness.resource("application.properties", "micronaut.server.port=-1\ngraphql.greeting.text=changed\n");
            harness.reload();
            assertTrue(warned(appender, "Not recreating the GraphQL bean"), "The reloader warns that the change waits for the compilation");
            assertEquals(generation, harness.generation());
            assertSame(served, harness.context().getBean(GraphQL.class));
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void schemaFilesThatWereNotCompiledAreToldOfOnceASourceThatDidNotCompileIsFixed() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            Path compiled = Files.createDirectories(project.resolve("compiled/src/main/resources/graphql"));
            Files.writeString(compiled.resolve("schema.graphqls"), BOOK_SCHEMA);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.schema.dir=" + compiled);
            String other = "package example; public class Other { }";
            harness.source("example.Other", other);
            startBooks(harness);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            // a source that has nothing to do with the schema fails the compilations that the reloader asks for, one for
            // each schema file. The harness would fail these reloads, for the last failure
            int generation = harness.generation();
            Path source = Files.writeString(project.resolve("src/main/java/example/Other.java"), "package example; public clas Other { }");
            harness.runtime().changed(Set.of(source), Set.of());
            await("The source does not compile", () -> harness.runtime().lastFailure().isPresent());
            Path schema = project.resolve("src/main/resources").resolve(SCHEMA_FILE);
            for (Path file : List.of(schema, schema.resolveSibling("more.graphqls"))) {
                Object failure = harness.runtime().lastFailure().orElseThrow();
                Files.writeString(file, file.equals(schema) ? BOOK_SCHEMA_WITH_PAGES : "extend type Book { more: String }");
                harness.runtime().changed(Set.of(file), Set.of());
                await("The sources do not compile for " + file, () -> harness.runtime().lastFailure().filter(last -> last != failure).isPresent());
            }
            assertFalse(warned(appender, "graphqls"), "The reloader warns before the sources compile");

            // the edit of the source is undone: no class changed, so the application goes on with the old schema
            Files.writeString(source, other);
            harness.runtime().changed(Set.of(source), Set.of());
            await("The reloader warns of the last schema file", () -> warned(appender, "more.graphqls"));
            assertTrue(warned(appender, "schema.graphqls"), "The reloader warns of the first schema file too");
            assertEquals(generation, harness.generation());
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void configurationTheRequestsAreServedWithRestartsTheApplication() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            startBooks(harness);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));
            get(harness, "/graphql/schema", 404);

            // the endpoint of the schema is added: only a new context has its route
            int generation = harness.generation();
            harness.resource("application.properties", "micronaut.server.port=-1\ngraphql.schema.printer.enabled=true\n");
            harness.reload();
            assertEquals(generation + 1, harness.generation());
            assertTrue(get(harness, "/graphql/schema", 200).contains("type Book"));

            // the endpoint of the schema moves with that of GraphQL, in the same generation
            generation = harness.generation();
            harness.resource("application.properties", "micronaut.server.port=-1\ngraphql.schema.printer.enabled=true\ngraphql.path=/gql\n");
            harness.reload();
            assertEquals(generation, harness.generation());
            assertTrue(get(harness, "/gql/schema", 200).contains("type Book"));
            get(harness, "/graphql/schema", 404);

            // the executor and the controller copy the limits when they are created: nothing else changes here, so only
            // the limit asks for the restart
            harness.resource("application.properties", "micronaut.server.port=-1\ngraphql.schema.printer.enabled=true\ngraphql.path=/gql\n"
                + "graphql.execution.limits.max-document-length=5\n");
            harness.reload();
            assertEquals(generation + 1, harness.generation());
            assertTrue(post(harness, "/gql", "{ book { title } }").body().contains("The document is longer than the maximum of 5 characters"));
        }
    }

    @Test
    void aRunningSubscriptionGoesOnWhenAnInterceptorLooksTheChangedSchemaUp() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("micronaut.server.port", "-1").property("graphql.graphql-ws.enabled", "true");
            harness.resource(SCHEMA_FILE, "type Query { hello: String } type Subscription { ticks: Int }");
            harness.source("example.GraphQLFactory", TICKS_FACTORY);
            harness.source("example.SchemaInterceptor", SCHEMA_INTERCEPTOR);
            harness.start();
            assertTrue(query(harness, "{ hello }").contains("\"fields\":\"1\""));
            GraphQLWs ws = GraphQLWs.connect(client, uri(harness, "/graphql-ws"));
            assertTrue(ws.subscribe("1", "subscription { ticks }").contains("\"ticks\""));

            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, "type Query { hello: String added: String } type Subscription { ticks: Int }");
            harness.reload();
            assertEquals(generation, harness.generation());
            // the interceptor looks up the schema that was created again
            assertTrue(query(harness, "{ added }").contains("\"fields\":\"2\""));
            ws.messages.clear();
            for (int i = 0; i < 5; i++) {
                String message = ws.next();
                assertTrue(message.contains("\"next\"") && message.contains("\"ticks\""), message);
            }
            ws.close();
        }
    }

    @Test
    void aSchemaFileTheApplicationParsesThatIsNotValidFailsTheRequestsUntilItIsRepaired() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("graphql.schema.locations", "classpath:" + SCHEMA_FILE);
            startBooks(harness);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA_WITH_PAGES.replace("Int", "Missing"));
            harness.reload();
            for (int i = 0; i < 2; i++) {
                assertEquals(500, post(harness, "/graphql", "{ book { title } }").statusCode());
            }

            harness.resource(SCHEMA_FILE, BOOK_SCHEMA_WITH_PAGES);
            harness.reload();
            assertEquals(generation, harness.generation());
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
        }
    }

    @Test
    void aSchemaFileSavedAgainWhileTheApplicationRestartsIsNotStale() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // the start of the generation with the changed schema saves the first one again
            harness.source("example.Editor", """
                package example;

                import java.nio.file.Files;
                import java.nio.file.Path;

                @io.micronaut.context.annotation.Context
                public class Editor {
                    public Editor() throws java.io.IOException {
                        Path schema = Path.of("%s");
                        String added = "\\n# saved";
                        String content = Files.readString(schema);
                        if (content.endsWith(added)) {
                            Files.writeString(schema, content.substring(0, content.length() - added.length()));
                        }
                    }
                }
                """.formatted(project.resolve("src/main/resources").resolve(SCHEMA_FILE).toString().replace('\\', '/')));
            harness.resource("graphql/other.graphqls", "type Other { id: ID }");
            startBooks(harness);

            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA_WITH_PAGES + "\n# saved");
            // changed too, and not saved again
            harness.resource("graphql/other.graphqls", "type Other { id: ID name: String }");
            harness.reload();
            harness.runtime().awaitGeneration(generation + 2, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertFalse(warned(appender, "Compile the module"), "The development runtime compiled the module");
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void theTimeoutsOfFieldsApplyToTheChangedSchema() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("micronaut.server.port", "-1").property("graphql.execution.field-timeout", "200ms")
                .property("graphql.execution.field-timeouts.Query.slow", "100ms");
            harness.resource(SCHEMA_FILE, "type Query { hello: String slow: String } type Subscription { ticks: Int }");
            // a field with a name that starts with slow has no value
            harness.source("example.GraphQLFactory", TICKS_FACTORY.replace("environment -> environment.getField().getName()",
                "environment -> environment.getField().getName().startsWith(\"slow\")"
                    + " ? new java.util.concurrent.CompletableFuture<String>() : environment.getField().getName()"));
            harness.start();
            assertTimedOut(query(harness, "{ hello slow }"), "slow");

            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, "type Query { hello: String slow: String slowAdded: String } type Subscription { ticks: Int }");
            harness.reload();
            assertEquals(generation, harness.generation());
            assertTimedOut(query(harness, "{ hello slow slowAdded }"), "slow", "slowAdded");
        }
    }

    private static void assertTimedOut(String result, String... fields) throws IOException {
        Map<String, Object> response = JsonMapper.createDefault().readValue(result, Argument.mapOf(String.class, Object.class));
        Map<String, Object> data = new HashMap<>(Map.of("hello", "hello"));
        // the classification of each error by its path, as every field has an error of its own
        Map<Object, Object> expected = new HashMap<>();
        for (String field : fields) {
            data.put(field, null);
            expected.put(List.of(field), "TIMEOUT");
        }
        assertEquals(data, response.get("data"), result);
        Map<Object, Object> classifications = new HashMap<>();
        for (Object error : assertInstanceOf(List.class, response.get("errors"), result)) {
            Map<?, ?> fieldError = assertInstanceOf(Map.class, error, result);
            Map<?, ?> extensions = assertInstanceOf(Map.class, fieldError.get("extensions"), result);
            assertNull(classifications.put(fieldError.get("path"), extensions.get("classification")), result);
        }
        assertEquals(expected, classifications, result);
    }

    @Test
    void aFieldWithATimeoutIsRemovedAndRestored() throws Exception {
        String check = "io.micronaut.graphql.FieldTimeoutCheck";
        ListAppender<ILoggingEvent> appender = attachAppender(check);
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("micronaut.server.port", "-1").property("graphql.execution.field-timeouts.Book.pages", "1s");
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA_WITH_PAGES);
            harness.source("example.Book", BOOK);
            harness.source("example.BookApi", BOOK_API.formatted("one"));
            harness.start();
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            assertEquals(List.of(), appender.list);

            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));
            assertEquals(1, appender.list.size());
            assertTrue(appender.list.getFirst().getFormattedMessage().contains("names Book.pages, which is no field of the schema"));

            harness.resource(SCHEMA_FILE, BOOK_SCHEMA_WITH_PAGES);
            harness.reload();
            harness.runtime().awaitGeneration(generation + 2, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            assertEquals(1, appender.list.size());
        } finally {
            ((Logger) LoggerFactory.getLogger(check)).detachAppender(appender);
        }
    }

    @Test
    void theDeveloperIsToldToCompileTheModuleWhenItsOnlySchemaFileIsDeleted() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // as when the build tool compiles the module: see theDeveloperIsToldToCompileTheModuleWhenTheDevelopmentRuntimeDoesNot
            Path compiled = Files.createDirectories(project.resolve("compiled/src/main/resources/graphql"));
            Files.writeString(compiled.resolve("schema.graphqls"), BOOK_SCHEMA);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.schema.dir=" + compiled);
            startBooks(harness);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            int generation = harness.generation();
            Path schema = project.resolve("src/main/resources").resolve(SCHEMA_FILE);
            Files.delete(schema);
            harness.runtime().changed(Set.of(), Set.of(schema));
            await("The reloader warns that the module must be compiled", () -> warned(appender, "Compile the module with the build tool"));
            assertEquals(generation, harness.generation());
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void aSchemaDirectoryThatIsAResourceRootIsCompiledAgain() throws Exception {
        assertSchemaDirectoryIsCompiledAgain("src/main/sdl");
    }

    @Test
    void aSchemaDirectoryThatIsAResourceRootNamedAsTheRecordedPathIsCompiledAgain() throws Exception {
        // the path of the file ends with the one that the processor records, graphql/book.graphqls
        assertSchemaDirectoryIsCompiledAgain("src/main/graphql");
    }

    private void assertSchemaDirectoryIsCompiledAgain(String directory) throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // the processor records the file as graphql/book.graphqls, which is book.graphqls in the resource root
            Path schema = Files.createDirectories(project.resolve(directory)).resolve("book.graphqls");
            Files.writeString(schema, BOOK_SCHEMA);
            startBooksOf(harness, directory);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            int generation = harness.generation();
            Files.writeString(schema, BOOK_SCHEMA_WITH_PAGES);
            harness.runtime().changed(Set.of(schema), Set.of());
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));

            // a file is added, whose field no method resolves, and deleted again
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            generation = harness.generation();
            Path more = Files.writeString(schema.resolveSibling("more.graphqls"), "extend type Query { again: Book }");
            harness.runtime().changed(Set.of(more), Set.of());
            await("The added file is compiled", () -> harness.runtime().lastFailure().isPresent());
            Files.delete(more);
            harness.runtime().changed(Set.of(), Set.of(more));
            await("The sources compile without the file", () -> harness.runtime().lastFailure().isEmpty());
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertEquals(generation, harness.generation());
            assertFalse(warned(appender, "Compile the module"), "The development runtime compiled the module");
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void aSchemaFileOutsideTheResourceRootsIsCompiledWithAChangedResolver() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            Path schema = Files.createDirectories(project.resolve("sdl")).resolve("book.graphqls");
            Files.writeString(schema, BOOK_SCHEMA);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.schema.dir=sdl");
            harness.property("micronaut.server.port", "-1");
            harness.source("example.Book", BOOK);
            harness.source("example.BookApi", BOOK_API.formatted("one"));
            harness.source("example.Other", "package example; public class Other { }");
            harness.start();

            // no watch tells of the file, and a class that is no resolver is compiled without it
            Files.writeString(schema, BOOK_SCHEMA_WITH_PAGES);
            harness.source("example.Other", "package example; public class Other { public int value; }");
            harness.reload();
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));

            harness.source("example.BookApi", BOOK_API.formatted("two"));
            harness.reload();
            assertEquals("{\"data\":{\"book\":{\"title\":\"two\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));

            // a full reload compiles every source
            int generation = harness.generation();
            Files.writeString(schema, BOOK_SCHEMA);
            harness.runtime().reload();
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));
        }
    }

    @Test
    void theDeveloperIsToldToCompileASchemaDirectoryThatIsAResourceRoot() throws Exception {
        Path schema = Files.createDirectories(project.resolve("src/main/sdl")).resolve("book.graphqls");
        Files.writeString(schema, BOOK_SCHEMA);
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            startBooksOf(harness, "src/main/sdl");
        }
        // the classes are those that the build tool compiled: the harness deletes its own when it starts
        Files.move(project.resolve("build/classes"), project.resolve("compiled"));
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.manifest("compile.mode", "build-tool");
            harness.manifest("compile.java.output", "compiled");
            harness.manifest("reloadable", "compiled");
            startBooksOf(harness, "src/main/sdl");
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            int generation = harness.generation();
            Files.writeString(schema, BOOK_SCHEMA_WITH_PAGES);
            harness.runtime().changed(Set.of(schema), Set.of());
            await("The reloader warns of the changed file", () -> warned(appender, "Compile the module with the build tool"));
            appender.list.clear();
            Files.delete(schema);
            harness.runtime().changed(Set.of(), Set.of(schema));
            await("The reloader warns of the deleted file", () -> warned(appender, "Compile the module with the build tool"));
            assertEquals(generation, harness.generation());
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void theFileThatASchemaFileIsALinkToIsCompiledAgain() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            Path shared = linkSchemaFile(harness, "shared/book.graphqls");
            harness.property("micronaut.server.port", "-1");
            harness.source("example.Book", BOOK);
            harness.source("example.BookApi", BOOK_API.formatted("one"));
            harness.start();
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));

            int generation = harness.generation();
            Files.writeString(shared, BOOK_SCHEMA_WITH_PAGES);
            harness.runtime().changed(Set.of(shared), Set.of());
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));

            // the link leads nowhere: the module has no schema file, and its schema is derived from the classes
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            generation = harness.generation();
            Files.delete(shared);
            harness.runtime().changed(Set.of(), Set.of(shared));
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));

            // and somewhere again
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            generation = harness.generation();
            Files.writeString(shared, BOOK_SCHEMA);
            harness.runtime().changed(Set.of(shared), Set.of());
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));
        }
    }

    @Test
    void theFileOfAnotherExtensionThatASchemaFileIsALinkToIsCompiledAgain() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        ListAppender<ILoggingEvent> compiler = attachAppender(COMPILER);
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // in the schema directory too, where the processor does not read it but by the link
            Path shared = linkSchemaFile(harness, "graphql/book.sdl");
            harness.property("micronaut.server.port", "-1");
            harness.source("example.Book", BOOK);
            harness.source("example.BookApi", BOOK_API.formatted("one"));
            harness.start();
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));

            int generation = harness.generation();
            Files.writeString(shared, BOOK_SCHEMA_WITH_PAGES);
            harness.runtime().changed(Set.of(shared), Set.of());
            harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            await("The reloader looked at the changed file", () -> compiler.list.stream()
                .anyMatch(event -> event.getFormattedMessage().startsWith("The application was compiled")));
            assertFalse(warned(appender, "Compile the module"), "The development runtime compiled the module");

            // no schema file leads to this one
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            appender.list.clear();
            harness.resource("graphql/other.sdl", BOOK_SCHEMA);
            harness.reload();
            assertEquals(List.of(), appender.list);
        } finally {
            detachAppender(appender);
            detachAppender(COMPILER, compiler);
        }
    }

    @Test
    void theFileThatALinkInALinkedSchemaDirectoryLeadsToIsCompiledAgain() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            Path resources = project.resolve("src/main/resources");
            harness.resource("book.sdl", BOOK_SCHEMA);
            Path shared = resources.resolve("book.sdl");
            // in the resources by its path only, as the watches do not follow the link on the way
            Path outside = Files.createDirectories(project.resolve("outside/schemas"));
            Files.createSymbolicLink(outside.resolve("book.graphqls"), shared);
            Files.createSymbolicLink(resources.resolve("alias"), outside.getParent());
            harness.manifest("compile.java.options", "-Amicronaut.graphql.schema.dir=src/main/resources/alias/schemas");
            assertCompiledAgainFor(harness, shared);
        }
    }

    @Test
    void theFileThatALinkInALinkedResourceRootLeadsToIsCompiledAgain() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.resource("book.sdl", BOOK_SCHEMA);
            Path shared = project.resolve("src/main/resources/book.sdl");
            Path outside = Files.createDirectories(project.resolve("outside/schemas"));
            Files.createSymbolicLink(outside.resolve("book.graphqls"), shared);
            Files.createSymbolicLink(project.resolve("linked"), outside.getParent());
            harness.manifest("resources.other", "linked");
            harness.manifest("compile.java.options", "-Amicronaut.graphql.schema.dir=linked/schemas");
            assertCompiledAgainFor(harness, shared);
        }
    }

    @Test
    void theFileThatALinkInTheSchemaDirectoryOfLinkedResourcesLeadsToIsCompiledAgain() throws Exception {
        Path outside = Files.createDirectories(project.resolve("outside/graphql"));
        Path shared = Files.writeString(Files.createDirectories(project.resolve("shared")).resolve("book.sdl"), BOOK_SCHEMA);
        Files.createSymbolicLink(outside.resolve("book.graphqls"), shared);
        Files.createSymbolicLink(Files.createDirectories(project.resolve("src/main")).resolve("resources"), outside.getParent());
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.manifest("resources.other", "shared");
            assertCompiledAgainFor(harness, shared);
        }
    }

    /**
     * Starts an application that is compiled with a file, and changes the file.
     */
    private void assertCompiledAgainFor(ReloadHarness harness, Path file) throws Exception {
        harness.property("micronaut.server.port", "-1");
        harness.source("example.Book", BOOK);
        harness.source("example.BookApi", BOOK_API.formatted("one"));
        harness.start();
        assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));

        int generation = harness.generation();
        Files.writeString(file, BOOK_SCHEMA_WITH_PAGES);
        harness.runtime().changed(Set.of(file), Set.of());
        harness.runtime().awaitGeneration(generation + 1, RELOAD_TIMEOUT);
        assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
    }

    @Test
    void theFileThatASchemaFileBecameALinkToIsAppliedInPlace() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("graphql.schema.locations", "classpath:" + SCHEMA_FILE);
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA);
            harness.property("micronaut.server.port", "-1");
            harness.source("example.Book", BOOK);
            harness.source("example.BookApi", BOOK_API.formatted("one"));
            harness.start();
            int generation = harness.generation();
            // the links are looked for when another file changes, and there is none yet
            harness.resource("static/site.css", "body { }");
            harness.reload();
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));

            Path schema = project.resolve("src/main/resources").resolve(SCHEMA_FILE);
            Files.delete(schema);
            Path shared = linkSchemaFile(harness, "shared/book.sdl");
            harness.runtime().changed(Set.of(schema), Set.of());
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));

            Files.writeString(shared, BOOK_SCHEMA_WITH_PAGES);
            harness.runtime().changed(Set.of(shared), Set.of());
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            assertEquals(generation, harness.generation());
        }
    }

    @Test
    void theFileThatASchemaFileTheApplicationParsesIsALinkToIsAppliedInPlace() throws Exception {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            harness.property("graphql.schema.locations", "classpath:" + SCHEMA_FILE);
            Path shared = linkSchemaFile(harness, "shared/book.sdl");
            harness.property("micronaut.server.port", "-1");
            harness.source("example.Book", BOOK);
            harness.source("example.BookApi", BOOK_API.formatted("one"));
            harness.start();
            assertTrue(post(harness, "/graphql", "{ book { pages } }").body().contains("FieldUndefined"));

            int generation = harness.generation();
            Files.writeString(shared, BOOK_SCHEMA_WITH_PAGES);
            harness.runtime().changed(Set.of(shared), Set.of());
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            assertEquals(generation, harness.generation());
        }
    }

    @Test
    void theDeveloperIsToldOfTheFileThatASchemaFileIsALinkToWhenItWasNotCompiled() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            // the processor reads another directory, as when the build tool compiles the module
            Path compiled = Files.createDirectories(project.resolve("compiled/src/main/resources/graphql"));
            Files.writeString(compiled.resolve("schema.graphqls"), BOOK_SCHEMA);
            harness.manifest("compile.java.options", "-Amicronaut.graphql.schema.dir=" + compiled);
            Path shared = linkSchemaFile(harness, "shared/book.sdl");
            harness.property("micronaut.server.port", "-1");
            harness.source("example.Book", BOOK);
            harness.source("example.BookApi", BOOK_API.formatted("one"));
            harness.start();
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\"}}}", query(harness, "{ book { title } }"));

            int generation = harness.generation();
            Files.writeString(shared, BOOK_SCHEMA_WITH_PAGES);
            harness.runtime().changed(Set.of(shared), Set.of());
            await("The reloader warns that the module must be compiled", () -> warned(appender, "Compile the module with the build tool"));
            assertTrue(warned(appender, "shared/book.sdl"), "The reloader names the file that changed");
            assertEquals(generation, harness.generation());
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void theDeveloperIsToldToCompileTheFirstSchemaFileOfACodeFirstModule() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        try (ReloadHarness harness = startCompiledByTheBuildTool("")) {
            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA);
            harness.reload();
            await("The reloader warns of the first schema file", () -> warned(appender, "Compile the module with the build tool"));
            assertTrue(warned(appender, SCHEMA_FILE), "The reloader names the file that was added");
            assertEquals(generation, harness.generation());
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
        } finally {
            detachAppender(appender);
        }
    }

    @Test
    void aSchemaFileAddedToAModuleThatIsSetToBeCodeFirstIsNotCompiled() throws Exception {
        ListAppender<ILoggingEvent> appender = attachAppender();
        // the directory that the other option names is not read either, and the processor trims the mode
        try (ReloadHarness harness = startCompiledByTheBuildTool(
                "-Amicronaut.graphql.schema.mode= code-first,-Amicronaut.graphql.schema.dir=src/main/resources/sdl")) {
            int generation = harness.generation();
            harness.resource(SCHEMA_FILE, BOOK_SCHEMA);
            harness.resource("sdl/schema.graphqls", BOOK_SCHEMA);
            harness.reload();
            assertEquals("{\"data\":{\"book\":{\"title\":\"one\",\"pages\":42}}}", query(harness, "{ book { title pages } }"));
            harness.runtime().whenReady().get(RELOAD_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            assertEquals(generation, harness.generation());
            // what the reloader has compiled and warns of comes later: this does not wait for either
            assertTrue(appender.list.stream().noneMatch(event -> event.getFormattedMessage().contains("Compiling the application again")),
                "The reloader has the application compiled for a file that the processor does not read");
            assertFalse(warned(appender, "Compile the module"), "The processor reads no schema file of the module");
        } finally {
            detachAppender(appender);
        }
    }

    /**
     * Makes the schema file a symbolic link to another file of the resources.
     */
    private Path linkSchemaFile(ReloadHarness harness, String target) throws IOException {
        harness.resource(target, BOOK_SCHEMA);
        Path resources = project.resolve("src/main/resources");
        Files.createSymbolicLink(Files.createDirectories(resources.resolve("graphql")).resolve("schema.graphqls"), Path.of("..").resolve(target));
        return resources.resolve(target);
    }

    /**
     * Starts an application without schema files, whose classes the development runtime does not compile.
     */
    private ReloadHarness startCompiledByTheBuildTool(String options) throws IOException {
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            startCodeFirst(harness, options);
        }
        // the harness deletes its own classes when it starts
        Files.move(project.resolve("build/classes"), project.resolve("compiled"));
        ReloadHarness harness = ReloadHarness.inDirectory(project);
        harness.manifest("compile.mode", "build-tool");
        harness.manifest("compile.java.output", "compiled");
        harness.manifest("reloadable", "compiled");
        startCodeFirst(harness, options);
        return harness;
    }

    private static void startCodeFirst(ReloadHarness harness, String options) {
        harness.manifest("compile.java.options", options);
        harness.property("micronaut.server.port", "-1");
        harness.source("example.Book", BOOK);
        harness.source("example.BookApi", BOOK_API.formatted("one"));
        harness.start();
    }

    @Test
    void theReloaderExistsInDevelopmentModeOnly() throws Exception {
        try (ApplicationContext context = ApplicationContext.run()) {
            assertFalse(context.containsBean(Class.forName(RELOADER)));
        }
        // in development mode it exists while GraphQL is disabled too, to ask for the restart that enables it
        try (ApplicationContext context = ApplicationContext.run(Map.of(DevelopmentMode.PROPERTY, true, "graphql.enabled", false))) {
            assertTrue(context.containsBean(Class.forName(RELOADER)));
        }
    }

    private static void startBooks(ReloadHarness harness) {
        harness.property("micronaut.server.port", "-1");
        harness.resource(SCHEMA_FILE, BOOK_SCHEMA);
        harness.source("example.Book", BOOK);
        harness.source("example.BookApi", BOOK_API.formatted("one"));
        harness.start();
    }

    /**
     * Starts the application with the schema files of a directory that is a resource root too.
     */
    private static void startBooksOf(ReloadHarness harness, String directory) {
        harness.manifest("resources.other", directory);
        harness.manifest("compile.java.options", "-Amicronaut.graphql.schema.dir=" + directory);
        harness.property("micronaut.server.port", "-1");
        harness.source("example.Book", BOOK);
        harness.source("example.BookApi", BOOK_API.formatted("one"));
        harness.start();
    }

    /**
     * Waits for what follows a batch of the development runtime, on a thread of its own.
     */
    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + RELOAD_TIMEOUT.toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, what + " within " + RELOAD_TIMEOUT);
            Thread.sleep(20);
        }
    }

    private static ListAppender<ILoggingEvent> attachAppender() {
        return attachAppender(RELOADER);
    }

    private static ListAppender<ILoggingEvent> attachAppender(String logger) {
        // written by the thread that compiles the schema files, and read by the test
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

    /**
     * A residual of core, not of GraphQL: a bean definition of the parent tier keeps, on its static executable methods
     * ({@code $EXEC}), the environment of the last context that loaded it. The development runtime loads the definition
     * of the heartbeat task of discovery-core, which the WebSocket support brings, in one generation and not in the
     * next, so the environment of a retired generation stays on {@code $HeartbeatTask$Definition.$EXEC}. Loading it in
     * the current context configures it with the current environment.
     */
    @SuppressWarnings("unchecked")
    private static void releaseCoreResidual(ApplicationContext context) throws ReflectiveOperationException {
        // disabled, the definition is not among the context's references: it is created as the context would create it
        Class<?> type = Class.forName("io.micronaut.health.$HeartbeatTask$Definition", true, ApplicationContext.class.getClassLoader());
        Constructor<?> constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        ((BeanDefinitionReference<Object>) constructor.newInstance()).load(context);
    }

    private String query(ReloadHarness harness, String query) throws IOException, InterruptedException {
        return query(harness, "/graphql", query);
    }

    private String query(ReloadHarness harness, String path, String query) throws IOException, InterruptedException {
        HttpResponse<String> response = post(harness, path, query);
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }

    private HttpResponse<String> post(ReloadHarness harness, String path, String query) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri(harness, path))
            // a field that is not timed out fails its test rather than have it wait
            .timeout(RELOAD_TIMEOUT)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"query\":\"" + query + "\"}"))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String graphiql(ReloadHarness harness) throws IOException, InterruptedException {
        return get(harness, "/graphiql", 200);
    }

    private String get(ReloadHarness harness, String path, int status) throws IOException, InterruptedException {
        HttpResponse<String> response = client.send(HttpRequest.newBuilder(uri(harness, path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        return response.body();
    }

    private static URI uri(ReloadHarness harness, String path) {
        return harness.context().getBean(EmbeddedServer.class).getURI().resolve(path);
    }

    private static void assertReloaderPresent(ApplicationContext context) {
        // the bean that recreates the GraphQL bean exists in development mode only
        try {
            assertTrue(context.containsBean(Class.forName(RELOADER, true, context.getClassLoader())));
        } catch (ClassNotFoundException e) {
            throw new AssertionError(RELOADER + " is not on the classpath", e);
        }
    }

    /**
     * A client of the {@code graphql-transport-ws} protocol, enough to run one operation at a time.
     */
    private static final class GraphQLWs implements WebSocket.Listener {

        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        private final CompletableFuture<Integer> closed = new CompletableFuture<>();
        private final StringBuilder partial = new StringBuilder();
        private WebSocket socket;

        static GraphQLWs connect(HttpClient client, URI uri) throws Exception {
            GraphQLWs ws = new GraphQLWs();
            URI webSocketUri = new URI("ws", null, uri.getHost(), uri.getPort(), uri.getPath(), null, null);
            ws.socket = client.newWebSocketBuilder()
                .subprotocols("graphql-transport-ws")
                .buildAsync(webSocketUri, ws)
                .get(10, TimeUnit.SECONDS);
            ws.send("{\"type\":\"connection_init\"}");
            String ack = ws.next();
            assertTrue(ack.contains("connection_ack"), ack);
            return ws;
        }

        /**
         * Runs a query and returns its {@code next} message, once the operation completed.
         */
        String execute(String id, String query) throws Exception {
            send("{\"id\":\"" + id + "\",\"type\":\"subscribe\",\"payload\":{\"query\":\"" + query + "\"}}");
            String next = next();
            assertTrue(next.contains("\"next\""), next);
            String complete = next();
            assertTrue(complete.contains("\"complete\""), complete);
            return next;
        }

        /**
         * Starts a subscription and returns its first {@code next} message.
         */
        String subscribe(String id, String subscription) throws Exception {
            send("{\"id\":\"" + id + "\",\"type\":\"subscribe\",\"payload\":{\"query\":\"" + subscription + "\"}}");
            String next = next();
            assertTrue(next.contains("\"next\""), next);
            return next;
        }

        boolean awaitClosed() throws Exception {
            try {
                closed.get(10, TimeUnit.SECONDS);
                return true;
            } catch (java.util.concurrent.TimeoutException e) {
                return false;
            }
        }

        void close() throws Exception {
            socket.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(10, TimeUnit.SECONDS);
            awaitClosed();
        }

        private void send(String text) throws Exception {
            socket.sendText(text, true).get(10, TimeUnit.SECONDS);
        }

        private String next() throws InterruptedException {
            String message = messages.poll(10, TimeUnit.SECONDS);
            assertNotNull(message, "No message within 10 seconds");
            return message;
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                messages.add(partial.toString());
                partial.setLength(0);
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            closed.complete(statusCode);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            closed.complete(-1);
        }
    }
}
