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
package io.micronaut.graphql.test

import graphql.GraphQL
import graphql.GraphqlErrorBuilder
import graphql.execution.DataFetcherResult
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.core.type.Argument
import io.micronaut.http.client.HttpClient
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Duration

class GraphQLTesterSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ["spec.name": "GraphQLTesterSpec"])

    @Shared
    @AutoCleanup
    HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

    @Shared
    GraphQLTester inProcess = server.applicationContext.getBean(GraphQLTester)

    @Shared
    JsonMapper jsonMapper = server.applicationContext.getBean(JsonMapper)

    @Shared
    GraphQLTester overHttp = GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)

    @Unroll
    void "values of the data are navigated and converted #transport"() {
        when:
        def response = tester.document("{ books { title pages } first: books { title } }").execute()

        then:
        response.path("books[0].title").entity(String).isEqualTo("Excession").get() == "Excession"
        response.path("books[1]").entity(Book).isEqualTo(new Book("The Dispossessed", 387))
        response.path("books").entityList(Book).hasSize(2).contains(new Book("Excession", 451))
        response.path("books").path("[1].pages").entity(Integer).isEqualTo(387)
        response.path("first").entityList(Map).containsExactly([title: "Excession"], [title: "The Dispossessed"])
        response.path("books[2]").pathDoesNotExist()
        response.path("books[0].isbn").pathDoesNotExist()
        response.path("books[0]").hasValue()
        response.path("books").entity(Argument.listOf(Book)).get().size() == 2

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "a failed assertion says what was found #transport"() {
        given:
        def response = tester.document("{ books { title } }").execute()

        when:
        response.path("books[0].title").entity(String).isEqualTo("Excession!")

        then:
        AssertionError e = thrown()
        e.message == "Expected Excession! at 'books[0].title', but it is Excession"

        when:
        response.path("books").entityList(Book).hasSize(3)

        then:
        e = thrown()
        e.message.startsWith("Expected 3 elements at 'books', but there are 2")

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "variables, the operation name and documents from the classpath #transport"() {
        expect:
        tester.documentName("books").operationName("Books").variable("min", 400).execute()
                .path("books").entityList(Book).containsExactly(new Book("Excession", 451))

        when:
        tester.documentName("missing")

        then:
        IllegalArgumentException e = thrown()
        e.message == "No document graphql-test/missing.graphql or .gql on the classpath"

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "errors fail the access to data unless filtered or expected #transport"() {
        when:
        tester.document("{ books { title } partial }").execute().path("books")

        then:
        AssertionError e = thrown()
        e.message.contains("The response has errors that are neither filtered nor expected")
        e.message.contains("partial failed at partial")

        when:
        def response = tester.document("{ books { title } partial }").execute()

        then:
        response.errors().expect { it.message() == "partial failed" && it.pathString() == "partial" }
                .path("partial").valueIsNull()
        tester.document("{ partial }").execute().errors().filter { it.message().startsWith("partial") }.verify()

        when:
        tester.document("{ partial }").execute().errors().expect { it.message() == "other" }

        then:
        e = thrown()
        e.message.contains("No error matches; the errors are")

        when:
        tester.document("{ partial }").executeAndVerify()

        then:
        thrown(AssertionError)

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "a request error has no data #transport"() {
        when:
        def response = tester.document("{ nope }").execute()

        then:
        response.errors().satisfy { errors ->
            assert errors.size() == 1
            assert errors[0].classification() == "ValidationError"
            assert errors[0].locations() == [[line: 1, column: 3]]
        }
        response.toMap().containsKey("data") == false
        response.path("books").pathDoesNotExist()

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    @Unroll
    void "a subscription gives a response per event #transport"() {
        when:
        def responses = tester.document("subscription { ticks }").executeSubscription().take(5)

        then:
        responses*.path("ticks")*.entity(Integer)*.get() == [1, 2, 3]

        when:
        def first = tester.document("subscription { ticks }").executeSubscription().take(1)

        then:
        first.size() == 1

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    void "an index of a path must be a number"() {
        when:
        inProcess.document("{ books { title } }").execute().path("books[*].title")

        then:
        IllegalArgumentException e = thrown()
        e.message == "Invalid index [*] in the path: books[*].title"
    }

    @Unroll
    void "a subscription that is not executed gives one response with its errors #transport"() {
        when:
        def responses = tester.document("subscription { nope }").executeSubscription().take(5)

        then:
        responses.size() == 1
        responses[0].errors().expect { it.classification() == "ValidationError" }.path("ticks").pathDoesNotExist()

        where:
        transport   | tester
        "in process" | inProcess
        "over HTTP"  | overHttp
    }

    void "a response that does not come in time fails"() {
        when:
        inProcess.withTimeout(Duration.ofMillis(50)).document("{ slow }").execute()

        then:
        AssertionError e = thrown()
        e.message == "No response within PT0.05S"
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLTesterSpec")
    static class SchemaFactory {

        @Bean
        GraphQL graphQL() {
            def registry = new SchemaParser().parse('''
                type Query { books(minPages: Int): [Book!]!, partial: String, slow: String }
                type Book { title: String!, pages: Int! }
                type Subscription { ticks: Int }
                ''')
            def books = [[title: "Excession", pages: 451], [title: "The Dispossessed", pages: 387]]
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("books", { env ->
                                Integer min = env.getArgument("minPages")
                                min == null ? books : books.findAll { it.pages >= min }
                            } as DataFetcher)
                            .dataFetcher("partial", { env ->
                                DataFetcherResult.newResult()
                                        .error(GraphqlErrorBuilder.newError(env).message("partial failed").build())
                                        .build()
                            } as DataFetcher)
                            .dataFetcher("slow", { env ->
                                java.util.concurrent.CompletableFuture.supplyAsync({ "late" },
                                        java.util.concurrent.CompletableFuture.delayedExecutor(2, java.util.concurrent.TimeUnit.SECONDS))
                            } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("ticks", { Flux.just(1, 2, 3) } as DataFetcher))
                    .build()
            GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
