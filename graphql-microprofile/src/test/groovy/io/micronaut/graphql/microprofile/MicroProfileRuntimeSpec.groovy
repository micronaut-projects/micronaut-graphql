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

import graphql.ErrorType
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.ExecutionStepInfo
import graphql.execution.MergedField
import graphql.execution.ResultPath
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.language.Field
import graphql.schema.DataFetchingEnvironment
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.GraphQLSchema
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLExecutionConfiguration
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLHttpConfiguration
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.GraphQLSchemaController
import io.micronaut.http.HttpRequest
import io.micronaut.http.context.ServerRequestContext
import org.eclipse.microprofile.graphql.GraphQLException
import spock.lang.Shared
import spock.util.concurrent.PollingConditions

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

import static graphql.Scalars.GraphQLString

/**
 * The runtime support for MicroProfile GraphQL: its configuration, its rule for the messages of
 * exceptions, and the partial results of a GraphQLException.
 */
class MicroProfileRuntimeSpec extends CompilingSpec {

    private static final String API = '''
        package test;

        import java.time.LocalDate;
        import java.util.Arrays;
        import java.util.List;
        import java.util.concurrent.CompletableFuture;
        import java.util.concurrent.CompletionStage;
        import org.eclipse.microprofile.graphql.*;

        class UnknownHeroException extends Exception {
            UnknownHeroException(String message) { super(message); }
        }

        class SecretException extends Exception {
            SecretException(String message) { super(message); }
        }

        class TransitiveSecretException extends SecretException {
            TransitiveSecretException(String message) { super(message); }
        }

        class PublicException extends RuntimeException {
            PublicException(String message) { super(message); }
        }

        interface Classified { }

        interface TopSecret extends Classified { }

        class AgentException extends Exception implements TopSecret {
            AgentException(String message) { super(message); }
        }

        class DoubleAgentException extends AgentException {
            DoubleAgentException(String message) { super(message); }
        }

        class ClassifiedException extends Exception implements graphql.GraphQLError {
            ClassifiedException(String message) { super(message); }
            @Override
            public List<graphql.language.SourceLocation> getLocations() { return null; }
            @Override
            public graphql.ErrorClassification getErrorType() { return graphql.ErrorType.ValidationError; }
            @Override
            public java.util.Map<String, Object> getExtensions() { return java.util.Map.of("reason", "retired"); }
        }

        @GraphQLApi
        public class Api {

            @Query
            public String checked() throws UnknownHeroException { throw new UnknownHeroException("No such hero"); }

            @Query
            public String unchecked() { throw new IllegalStateException("Database password is 1234"); }

            @Query
            public String hidden() throws SecretException { throw new TransitiveSecretException("Secret plan"); }

            @Query
            public String agent() throws AgentException { throw new DoubleAgentException("Bond"); }

            @Query
            public String silent() throws Exception { throw new Exception(); }

            @Query
            public String wrappedChecked() throws Exception { return failed(new UnknownHeroException("No such hero")).get(); }

            @Query
            public String wrappedUnchecked() throws Exception { return failed(new IllegalStateException("Database password is 1234")).get(); }

            @Query
            public String wrappedHidden() throws Exception { return failed(new SecretException("Secret plan")).get(); }

            @Query
            public String classified() throws ClassifiedException { throw new ClassifiedException("The hero retired"); }

            @Query
            public String wrappedClassified() throws Exception { return failed(new ClassifiedException("The hero retired")).get(); }

            @Query
            public String wrappedShown() throws Exception { return failed(new PublicException("Try again later")).get(); }

            private static CompletableFuture<String> failed(Throwable error) { return CompletableFuture.failedFuture(error); }

            @Query
            public String shown() { throw new PublicException("Try again later"); }

            @Query
            public String graphql() throws GraphQLException { throw new GraphQLException("Not allowed"); }

            @Query
            public List<String> partial() throws GraphQLException {
                throw new GraphQLException("Failed to find one or more heroes", Arrays.asList("Iron Man", null, "Hulk"));
            }

            @Query
            public CompletionStage<List<String>> partialLater() {
                return CompletableFuture.failedFuture(new GraphQLException("Later", Arrays.asList(null, "Thor")));
            }

            @Query
            public String blocked() {
                try {
                    Thread.sleep(30_000);
                } catch (InterruptedException e) {
                    System.setProperty("test.blocked.interrupted", "true");
                }
                return "late";
            }

            @Query
            public String checkIn(@DateFormat("dd/MM/yyyy") LocalDate date) { return date.toString(); }

            @Query
            public Integer count(@NumberFormat("0 heroes") Integer count) { return count; }

            @Query
            public String havoc() { throw new OutOfMemoryError("A hero used all the memory"); }

            @Query
            public CompletionStage<String> havocLater() {
                return CompletableFuture.failedFuture(new StackOverflowError("A hero recursed"));
            }
        }
        '''

    @Shared
    Path api

    void setupSpec() {
        api = compile("test.Api", API)
    }

    void "a checked exception shows its message, an unchecked one the default message, unless the lists of MicroProfile GraphQL say otherwise"() {
        given:
        ApplicationContext context = start([
            "mp.graphql.defaultErrorMessage": "Something went wrong",
            "mp.graphql.exceptionsBlackList": 'test.SecretException',
            "mp.graphql.showErrorMessage"   : 'test.PublicException, java.io.UncheckedIOException'], api)

        expect:
        message(context, "checked") == "No such hero"
        message(context, "unchecked") == "Something went wrong"
        message(context, "hidden") == "Something went wrong"
        message(context, "shown") == "Try again later"
        message(context, "graphql") == "Not allowed"

        and: "the lists are added to those of Micronaut GraphQL"
        with(context.getBean(GraphQLExecutionConfiguration).errors) {
            defaultMessage == "Something went wrong"
            showMessagesFor == ['test.PublicException', "java.io.UncheckedIOException"]
            hideMessagesFor == ['test.SecretException']
        }

        cleanup:
        context.close()
    }

    void "an exception that a future wraps shows its message as the one that the future failed with does: #field"() {
        given:
        ApplicationContext context = start([
            "mp.graphql.defaultErrorMessage": "Something went wrong",
            "mp.graphql.exceptionsBlackList": 'test.SecretException',
            "mp.graphql.exceptionsWhiteList": 'test.PublicException'], api)

        expect:
        message(context, field) == expected

        cleanup:
        context.close()

        where:
        field              | expected
        "wrappedChecked"   | "No such hero"
        "wrappedUnchecked" | "Something went wrong"
        "wrappedHidden"    | "Something went wrong"
        "wrappedShown"     | "Try again later"
    }

    void "a checked exception that is a GraphQLError keeps its classification and extensions, #description"() {
        given:
        ApplicationContext context = start([:], api)

        when:
        ExecutionResult result = execute(context, "{ $field }")

        then:
        result.errors.size() == 1
        with(result.errors[0]) {
            message == "The hero retired"
            errorType == ErrorType.ValidationError
            extensions == [reason: "retired"]
            path == [field]
        }

        cleanup:
        context.close()

        where:
        description           | field
        "thrown"              | "classified"
        "wrapped by a future" | "wrappedClassified"
    }

    void "the message of an unchecked exception is that of MicroProfile GraphQL by default"() {
        given:
        ApplicationContext context = start([:], api)

        expect:
        message(context, "unchecked") == "Server Error"

        cleanup:
        context.close()
    }

    void "the properties of MicroProfile GraphQL are read by #form"() {
        given:
        ApplicationContext context = start(properties, api)

        expect:
        message(context, "unchecked") == "Oops"
        message(context, "hidden") == "Oops"

        cleanup:
        context.close()

        where:
        form                                       | properties
        "their names in lower case, as environment variables give them" | ["mp.graphql.defaulterrormessage": "Oops", "mp.graphql.exceptionsblacklist": 'test.SecretException']
        "the names of the specification, rather than of its ConfigKey"   | ["mp.graphql.defaultErrorMessage": "Oops", "mp.graphql.hideErrorMessage": 'test.SecretException']
    }

    void "the message of an exception is hidden by its class, a superclass or an interface: #hidden"() {
        given:
        ApplicationContext context = start(["mp.graphql.exceptionsBlackList": hidden], api)

        expect:
        message(context, "agent") == "Server Error"
        message(context, "checked") == "No such hero"

        cleanup:
        context.close()

        where:
        hidden << ["test.DoubleAgentException", "test.AgentException", "test.TopSecret", "test.Classified",
                   "test.SecretException, , test.TopSecret,", ["test.SecretException", " test.TopSecret "]]
    }

    void "a checked exception without a message shows the default message"() {
        given:
        ApplicationContext context = start([:], api)

        expect:
        message(context, "silent") == "Server Error"

        cleanup:
        context.close()
    }

    void "the configuration of Micronaut GraphQL takes precedence over that of MicroProfile GraphQL"() {
        given:
        ApplicationContext context = start([
            "mp.graphql.defaultErrorMessage"            : "Oops",
            "graphql.execution.errors.default-message"  : "Internal error",
            "graphql.execution.errors.hide-messages-for": 'test.UnknownHeroException'], api)

        expect:
        message(context, "unchecked") == "Internal error"
        message(context, "checked") == "Internal error"

        cleanup:
        context.close()
    }

    void "the file of MicroProfile Config configures the application, which overrides it"() {
        given:
        Path config = Files.createTempDirectory("config")
        Files.createDirectories(config.resolve("META-INF"))
        Files.writeString(config.resolve("META-INF/microprofile-config.properties"),
            "mp.graphql.defaultErrorMessage=From the file\nmp.graphql.exceptionsBlackList=test.SecretException\n")
        ApplicationContext context = start([:], api, config)

        expect:
        message(context, "unchecked") == "From the file"
        message(context, "hidden") == "From the file"

        when: "the configuration of the application sets the same property"
        Files.writeString(config.resolve("application.properties"), "mp.graphql.defaultErrorMessage=From the application\n")
        context.close()
        context = start([:], api, config)

        then:
        message(context, "unchecked") == "From the application"

        cleanup:
        context.close()
    }

    void "every file of MicroProfile Config is read, and the highest config_ordinal wins: #first and #second"() {
        given:
        Path application = configFile("mp.graphql.exceptionsBlackList=test.SecretException\nshared=application\n" + first)
        Path dependency = configFile("mp.graphql.defaultErrorMessage=From the dependency\nshared=dependency\n" + second)
        ApplicationContext context = start([:], api, application, dependency)

        expect: "the properties that only one of them has"
        message(context, "unchecked") == "From the dependency"
        message(context, "hidden") == "From the dependency"

        and:
        context.getProperty("shared", String).get() == winner
        !context.containsProperty("config_ordinal")

        cleanup:
        context.close()

        where:
        first                  | second                 | winner
        ""                     | ""                     | "application"
        ""                     | "config_ordinal=101\n" | "dependency"
        "config_ordinal=200\n" | "config_ordinal=150\n" | "application"
        "config_ordinal=50\n"  | ""                     | "dependency"
        "config_ordinal=x\n"   | "config_ordinal=99\n"  | "application"
    }

    void "a file of MicroProfile Config that cannot be read is named by the error"() {
        given:
        Path config = configFile("first=1\nbroken=\\u12\n")

        when:
        start([:], api, config).close()

        then:
        def e = thrown(ConfigurationException)
        e.message == "Unable to read " + config.resolve("META-INF/microprofile-config.properties").toUri().toURL() + ": Malformed \\uxxxx encoding."
    }

    private static Path configFile(String content) {
        Path root = Files.createTempDirectory("config")
        Files.createDirectories(root.resolve("META-INF"))
        Files.writeString(root.resolve("META-INF/microprofile-config.properties"), content)
        return root
    }

    void "the partial results of a GraphQLException are the value of its field, with its error"() {
        given:
        ApplicationContext context = start([:], api)

        when:
        ExecutionResult result = execute(context, "{ partial }")

        then:
        result.data == [partial: ["Iron Man", null, "Hulk"]]
        result.errors*.message == ["Failed to find one or more heroes"]
        result.errors[0].path == ["partial"]

        when: "the result of the resolver completes with the exception"
        result = execute(context, "{ partialLater }")

        then:
        result.data == [partialLater: [null, "Thor"]]
        result.errors*.message == ["Later"]

        cleanup:
        context.close()
    }

    void "the partial results of a GraphQLException that a data fetcher of the application throws are the value of its field"() {
        given:
        GraphQLSchema schema = new SchemaGenerator().makeExecutableSchema(
            new SchemaParser().parse("type Query { partial: [String] none: [String] }"),
            RuntimeWiring.newRuntimeWiring().type("Query", { type ->
                type.dataFetcher("partial", { throw new GraphQLException("Failed to find one or more heroes", ["Iron Man", null]) })
                    .dataFetcher("none", { throw new GraphQLException("Failed to find any hero") })
            }).build())
        GraphQL graphQL = GraphQL.newGraphQL(schema).instrumentation(new PartialResultsInstrumentation()).build()

        when:
        ExecutionResult result = graphQL.execute("{ partial none }")

        then:
        result.data == [partial: ["Iron Man", null], none: null]
        result.errors*.path == [["partial"], ["none"]]
    }

    void "a GraphQLException whose partial results cannot be read fails its field with its error: #field, #failure"() {
        given:
        Path heroes = compile("test.UnreadableApi", UNREADABLE)
        ApplicationContext context = start([:], heroes)
        GraphQLRequest request = GraphQLRequest.builder("{ villains(failure: \"$failure\") { name $field } }").build()

        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(request).toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.data == [villains: [[name: "Loki", (field): null]]]
        result.errors*.message == ["No lair of Loki"]
        result.errors*.path == [["villains", 0, field]]

        cleanup:
        context.close()

        where:
        [field, failure] << [["lair", "lairLater", "lairs", "lairsLater"], ["exception", "error"]].combinations()
    }

    void "the partial results of a GraphQLException are read in the context of the request, as its message is: #field"() {
        given:
        Path lookouts = compile("test.LookoutApi", LOOKOUTS)
        ApplicationContext context = start([:], lookouts)

        when:
        ExecutionResult result = ServerRequestContext.with(HttpRequest.GET("/lookout"), {
            execute(context, "{ lookouts { $field } }")
        } as Supplier<ExecutionResult>)

        then:
        result.data == [lookouts: [[(field): "Seen at /lookout"]]]
        result.errors*.message == ["Failed at /lookout"]

        cleanup:
        context.close()

        where:
        field << ["report", "reportLater", "reports", "reportsNow", "reportsLater"]
    }

    void "a field ends when the message of its GraphQLException cannot be read"() {
        given:
        GraphQLException exception = new GraphQLException("Failed", ["Iron Man"]) {
            @Override
            String getMessage() {
                throw new IllegalStateException("No message")
            }
        }
        InstrumentationFieldFetchParameters parameters = new InstrumentationFieldFetchParameters(null, { null }, null, false)
        DataFetchingEnvironment environment = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
            .executionStepInfo(ExecutionStepInfo.newExecutionStepInfo().type(GraphQLString).path(ResultPath.parse("/partial")).build())
            .mergedField(MergedField.newMergedField(Field.newField("partial").build()).build())
            .build()

        when:
        CompletableFuture<?> value = (CompletableFuture<?>) new PartialResultsInstrumentation()
            .instrumentDataFetcher({ CompletableFuture.failedFuture(exception) }, parameters, null).get(environment)
        value.get(2, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause.message == "No message"
    }

    void "cancelling the value of a field cancels what its data fetcher returned"() {
        given:
        CompletableFuture<Object> pending = new CompletableFuture<>()
        InstrumentationFieldFetchParameters parameters = new InstrumentationFieldFetchParameters(null, { null }, null, false)

        when:
        CompletableFuture<?> value = (CompletableFuture<?>) new PartialResultsInstrumentation()
            .instrumentDataFetcher({ pending }, parameters, null).get(null)
        value.cancel(true)

        then:
        pending.cancelled
    }

    void "the partial results of a batch method are those of each object, with its error once: #field"() {
        given:
        Path heroes = compile("test.HeroApi", HEROES)
        ApplicationContext context = start([:], heroes)

        when:
        ExecutionResult result = execute(context, "{ heroes { name $field } }")

        then: "each object has its own, and the first the error"
        result.data == [heroes: [[name: "Iron Man", (field): values[0]], [name: "Thor", (field): values[1]], [name: "Hulk", (field): values[2]]]]
        result.errors*.message == ["No team for Thor"]
        result.errors*.path == [["heroes", 0, field]]

        cleanup:
        context.close()

        where:
        field        | values
        "team"       | ["Avengers", null, "Defenders"]
        "teamLater"  | ["Avengers", null, "Defenders"]
        "teamByHero" | ["Avengers", null, "Defenders"]
        "allies"     | [["Thor"], null, []]
        "joined"     | ["04/05/2012", null, "13/06/2008"]
    }

    void "the partial results of a batch method that are not one for each object are left out: #field"() {
        given:
        Path heroes = compile("test.HeroApi", HEROES)
        ApplicationContext context = start([:], heroes)

        when:
        ExecutionResult result = execute(context, "{ heroes { $field } }")

        then: "as those of a batch method that fails without any"
        result.data == [heroes: [[(field): null], [(field): null], [(field): null]]]
        result.errors*.message == ["No teams"] * 3
        result.errors*.path == [["heroes", 0, field], ["heroes", 1, field], ["heroes", 2, field]]

        cleanup:
        context.close()

        where:
        field << ["short", "notAList", "none"]
    }

    private static final String HEROES = '''
        package test;

        import java.time.LocalDate;
        import java.util.Arrays;
        import java.util.List;
        import java.util.Map;
        import java.util.concurrent.CompletableFuture;
        import java.util.concurrent.CompletionStage;
        import org.eclipse.microprofile.graphql.*;

        @io.micronaut.core.annotation.Introspected
        record Hero(String name) { }

        @GraphQLApi
        public class HeroApi {

            private static final List<String> TEAMS = Arrays.asList("Avengers", null, "Defenders");

            @Query
            public List<Hero> heroes() { return List.of(new Hero("Iron Man"), new Hero("Thor"), new Hero("Hulk")); }

            public List<String> team(@Source List<Hero> heroes) throws GraphQLException {
                throw new GraphQLException("No team for Thor", TEAMS);
            }

            public CompletionStage<List<String>> teamLater(@Source List<Hero> heroes) {
                return CompletableFuture.failedFuture(new GraphQLException("No team for Thor", TEAMS));
            }

            public Map<Hero, String> teamByHero(@Source List<Hero> heroes) throws GraphQLException {
                throw new GraphQLException("No team for Thor", Map.of(new Hero("Hulk"), "Defenders", new Hero("Iron Man"), "Avengers"));
            }

            public List<List<String>> allies(@Source List<Hero> heroes) throws GraphQLException {
                throw new GraphQLException("No team for Thor", Arrays.asList(List.of("Thor"), null, List.of()));
            }

            @DateFormat("dd/MM/yyyy")
            public List<LocalDate> joined(@Source List<Hero> heroes) throws GraphQLException {
                throw new GraphQLException("No team for Thor", Arrays.asList(LocalDate.of(2012, 5, 4), null, LocalDate.of(2008, 6, 13)));
            }

            @Name("short")
            public List<String> tooShort(@Source List<Hero> heroes) throws GraphQLException {
                throw new GraphQLException("No teams", List.of("Avengers"));
            }

            public List<String> notAList(@Source List<Hero> heroes) throws GraphQLException {
                throw new GraphQLException("No teams", "Avengers");
            }

            public List<String> none(@Source List<Hero> heroes) throws GraphQLException {
                throw new GraphQLException("No teams");
            }
        }
        '''

    private static final String LOOKOUTS = '''
        package test;

        import io.micronaut.core.annotation.NonBlocking;
        import io.micronaut.http.context.ServerRequestContext;
        import java.util.List;
        import java.util.concurrent.CompletableFuture;
        import java.util.concurrent.CompletionStage;
        import org.eclipse.microprofile.graphql.*;

        @io.micronaut.core.annotation.Introspected
        record Lookout(String name) { }

        /**
         * Looks up what it gives when it is asked.
         */
        class LookoutException extends GraphQLException {
            private final boolean batch;

            LookoutException(boolean batch) {
                this.batch = batch;
            }

            @Override
            public String getMessage() { return "Failed at " + path(); }

            @Override
            public Object getPartialResults() { return batch ? List.of("Seen at " + path()) : "Seen at " + path(); }

            private static String path() {
                return ServerRequestContext.currentRequest().map(request -> request.getPath()).orElse("no request");
            }
        }

        @GraphQLApi
        public class LookoutApi {

            // the fields below are fetched on a thread that does not have the request
            @Query
            public CompletionStage<List<Lookout>> lookouts() {
                CompletableFuture<List<Lookout>> lookouts = new CompletableFuture<>();
                onAnotherThread(() -> lookouts.complete(List.of(new Lookout("Heimdall"))));
                return lookouts;
            }

            public String report(@Source Lookout lookout) throws GraphQLException { throw new LookoutException(false); }

            public CompletionStage<String> reportLater(@Source Lookout lookout) { return failed(false); }

            public List<String> reports(@Source List<Lookout> lookouts) throws GraphQLException { throw new LookoutException(true); }

            @NonBlocking
            public List<String> reportsNow(@Source List<Lookout> lookouts) throws GraphQLException { throw new LookoutException(true); }

            public CompletionStage<List<String>> reportsLater(@Source List<Lookout> lookouts) { return failed(true); }

            private static <T> CompletableFuture<T> failed(boolean batch) {
                CompletableFuture<T> failed = new CompletableFuture<>();
                onAnotherThread(() -> failed.completeExceptionally(new LookoutException(batch)));
                return failed;
            }

            private static void onAnotherThread(Runnable action) {
                new Thread(() -> {
                    try {
                        // the value is waited for by then
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    action.run();
                }).start();
            }
        }
        '''

    private static final String UNREADABLE = '''
        package test;

        import java.util.List;
        import java.util.concurrent.CompletableFuture;
        import java.util.concurrent.CompletionStage;
        import org.eclipse.microprofile.graphql.*;

        @io.micronaut.core.annotation.Introspected
        record Villain(String name, @Ignore String failure) { }

        class UnreadableException extends GraphQLException {
            private final String failure;

            UnreadableException(Villain villain) {
                super("No lair of " + villain.name());
                this.failure = villain.failure();
            }

            @Override
            public Object getPartialResults() {
                if (failure.equals("error")) {
                    throw new NoClassDefFoundError("example/Missing");
                }
                throw new IllegalStateException("The session is closed");
            }
        }

        @GraphQLApi
        public class UnreadableApi {

            @Query
            public List<Villain> villains(String failure) { return List.of(new Villain("Loki", failure)); }

            public String lair(@Source Villain villain) throws GraphQLException { throw new UnreadableException(villain); }

            public CompletionStage<String> lairLater(@Source Villain villain) {
                return CompletableFuture.failedFuture(new UnreadableException(villain));
            }

            public List<String> lairs(@Source List<Villain> villains) throws GraphQLException {
                throw new UnreadableException(villains.get(0));
            }

            public CompletionStage<List<String>> lairsLater(@Source List<Villain> villains) {
                return CompletableFuture.failedFuture(new UnreadableException(villains.get(0)));
            }
        }
        '''

    void "a date that does not parse is reported with the argument it is the value of"() {
        given:
        ApplicationContext context = start([:], api)

        when:
        ExecutionResult result = execute(context, '{ checkIn(date: "Today") }')

        then:
        result.data == [checkIn: null]
        result.errors*.message == ["Invalid value for date: Text 'Today' could not be parsed at index 0"]

        cleanup:
        context.close()
    }

    void "with graphql.microprofile.legacy-date-parse-errors, a date that does not parse is reported as an exception while fetching data, as the TCK expects"() {
        given:
        ApplicationContext context = start(["graphql.microprofile.legacy-date-parse-errors": true], api)

        when:
        ExecutionResult result = execute(context, '{ checkIn(date: "Today") }')

        then:
        result.data == [checkIn: null]
        result.errors.size() == 1
        with(result.errors[0]) {
            message == "Exception while fetching data (/checkIn) : Text 'Today' could not be parsed at index 0"
            path == ["checkIn"]
            locations*.line == [1]
            locations*.column == [3]
            errorType == GraphQLErrorType.BAD_REQUEST
            extensions.argument == "date"
        }

        when: "another value that does not parse"
        result = execute(context, '{ count(count: "many") }')

        then: "keeps its message"
        result.errors*.message == ["Invalid value for count: 'many' does not match the number format '0 heroes'"]

        and: "as does an exception of a resolver"
        message(context, "checked") == "No such hero"
        message(context, "classified") == "The hero retired"

        cleanup:
        context.close()
    }

    void "a java.lang.Error that a resolver throws, or completes its result with, fails the execution rather than its field"() {
        given:
        ApplicationContext context = start([:], api)

        when:
        execute(context, "{ checked havoc }")

        then:
        ExecutionException e = thrown()
        e.cause instanceof OutOfMemoryError
        e.cause.message == "A hero used all the memory"

        when:
        execute(context, "{ havocLater }")

        then:
        e = thrown()
        e.cause instanceof StackOverflowError

        and: "another exception is still an error of its field"
        message(context, "unchecked") == "Server Error"

        cleanup:
        context.close()
    }

    void "responses have status 200 and the schema is served, unless the application says otherwise"() {
        given:
        Path config = Files.createTempDirectory("config")
        ApplicationContext context = start([:], api, config)

        expect:
        context.getBean(GraphQLHttpConfiguration).legacyStatusCodes
        context.containsBean(GraphQLSchemaController)

        when:
        Files.writeString(config.resolve("application.properties"),
            "graphql.http.legacy-status-codes=false\ngraphql.schema.printer.enabled=false\n")
        context.close()
        context = start([:], api, config)

        then:
        !context.getBean(GraphQLHttpConfiguration).legacyStatusCodes
        !context.containsBean(GraphQLSchemaController)

        when: "the file of MicroProfile Config says otherwise instead"
        Files.delete(config.resolve("application.properties"))
        Files.createDirectories(config.resolve("META-INF"))
        Files.writeString(config.resolve("META-INF/microprofile-config.properties"),
            "graphql.http.legacy-status-codes=false\ngraphql.schema.printer.enabled=false\n")
        context.close()
        context = start([:], api, config)

        then:
        !context.getBean(GraphQLHttpConfiguration).legacyStatusCodes
        !context.containsBean(GraphQLSchemaController)

        cleanup:
        context.close()
    }


    private static ExecutionResult execute(ApplicationContext context, String document) {
        return context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(document).build()).toCompletableFuture().get()
    }

    void "a blocking resolver that times out is interrupted, though its value is wrapped for partial results"() {
        given:
        System.clearProperty("test.blocked.interrupted")
        ApplicationContext context = start(["graphql.execution.field-timeouts.Query.blocked": "200ms"], api)

        when:
        ExecutionResult result = execute(context, "{ blocked }")

        then:
        result.errors*.errorType == [GraphQLErrorType.TIMEOUT]
        new PollingConditions(timeout: 10).eventually {
            assert System.getProperty("test.blocked.interrupted") == "true"
        }

        cleanup:
        System.clearProperty("test.blocked.interrupted")
        context?.close()
    }

    private static String message(ApplicationContext context, String field) {
        ExecutionResult result = execute(context, "{ $field }")
        assert result.errors.size() == 1
        return result.errors[0].message
    }
}
