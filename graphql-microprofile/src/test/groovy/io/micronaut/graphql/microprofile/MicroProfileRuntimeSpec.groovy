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
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLExecutionConfiguration
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLHttpConfiguration
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.GraphQLSchemaController
import spock.lang.Shared

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ExecutionException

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

        @GraphQLApi
        public class Api {

            @Query
            public String checked() throws UnknownHeroException { throw new UnknownHeroException("No such hero"); }

            @Query
            public String unchecked() { throw new IllegalStateException("Database password is 1234"); }

            @Query
            public String hidden() throws SecretException { throw new TransitiveSecretException("Secret plan"); }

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
        message(context, "unchecked") == GraphQLExecutionConfiguration.ErrorsConfiguration.DEFAULT_MESSAGE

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

    private static String message(ApplicationContext context, String field) {
        ExecutionResult result = execute(context, "{ $field }")
        assert result.errors.size() == 1
        return result.errors[0].message
    }
}
