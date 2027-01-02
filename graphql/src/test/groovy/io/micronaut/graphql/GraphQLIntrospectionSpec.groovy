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
package io.micronaut.graphql

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.annotation.security.PermitAll
import jakarta.annotation.security.RolesAllowed
import io.micronaut.graphql.security.GraphQLRolesResolver
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import org.reactivestreams.Publisher
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.atomic.AtomicInteger

class GraphQLIntrospectionSpec extends Specification {

    private static final String SCHEMA_QUERY = "{ __schema { queryType { name } } }"

    @AutoCleanup
    ApplicationContext context

    void "introspection can be turned off, which leaves __typename"() {
        given:
        start(["graphql.execution.introspection.enabled": false])

        expect:
        execute(SCHEMA_QUERY).errors[0].errorType.toString() == "IntrospectionDisabled"
        execute("{ __type(name: \"Query\") { name } }").errors[0].errorType.toString() == "IntrospectionDisabled"
        execute("{ __typename hello }").data == [__typename: "Query", hello: "world"]
    }

    void "introspection is open by default"() {
        given:
        start([:])

        expect:
        execute(SCHEMA_QUERY).data == [__schema: [queryType: [name: "Query"]]]
    }

    void "introspection restricted to roles is open to a user with one of them"() {
        given:
        start(["graphql.execution.introspection.roles": ["ADMIN"], "spec.roles": true])

        expect:
        execute(SCHEMA_QUERY, "ADMIN,USER").data == [__schema: [queryType: [name: "Query"]]]
        execute(SCHEMA_QUERY, "USER").errors[0].errorType.toString() == "IntrospectionDisabled"
        execute(SCHEMA_QUERY, null).errors[0].errorType.toString() == "IntrospectionDisabled"
    }

    void "introspection roles without a roles resolver fail at startup"() {
        when:
        start(["graphql.execution.introspection.roles": ["ADMIN"]])

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("graphql.execution.introspection.roles is set, but no bean finds the roles of a request's user")
    }

    void "a resolver method with an access annotation and no roles resolver fails at startup"() {
        when:
        start(["spec.secured-api": true])

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("The resolver method String audit() of " + SecuredApi.name)
        e.message.contains("has an access annotation, but no bean finds the roles of a request's user")
    }

    void "a resolver method that permits everyone needs no roles resolver"() {
        when:
        start(["spec.open-api": true])

        then:
        noExceptionThrown()
    }

    void "the roles of a request are found once for introspection"() {
        given:
        start(["graphql.execution.introspection.roles": ["ADMIN"], "spec.roles": true])
        HeaderRolesResolver.CALLS.set(0)

        expect:
        execute(SCHEMA_QUERY, "ADMIN").data == [__schema: [queryType: [name: "Query"]]]
        HeaderRolesResolver.CALLS.get() == 1
    }

    void "a customizer that gives the input a context of its own neither lifts the decision nor asks again: #roles"() {
        given:
        start(["graphql.execution.introspection.roles": ["ADMIN"], "spec.roles": true, "spec.fresh-input": true])
        HeaderRolesResolver.CALLS.set(0)
        FreshInputCustomizer.CALLS.set(0)

        when:
        ExecutionResult result = execute(SCHEMA_QUERY, roles)

        then:
        FreshInputCustomizer.CALLS.get() == 1
        HeaderRolesResolver.CALLS.get() == 1
        if (allowed) {
            assert result.data == [__schema: [queryType: [name: "Query"]]]
        } else {
            assert result.errors[0].errorType.toString() == "IntrospectionDisabled"
        }

        where:
        roles   | allowed
        "USER"  | false
        "ADMIN" | true
    }

    void "a roles resolver that reads the context sees what the request put there, though a customizer gives the input a context of its own: #roles"() {
        given:
        start(["graphql.execution.introspection.roles": ["ADMIN"], "spec.context-roles": true, "spec.fresh-input": true])

        when: "the request carries its user's roles in the context, as a graphql-ws connection carries its init payload"
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(SCHEMA_QUERY)
                .httpRequest(HttpRequest.POST("/graphql", ""))
                .build()
                .configureExecutionInput(input -> input.graphQLContext([(ContextRolesResolver.KEY): roles])))
                .toCompletableFuture().join()

        then:
        if (allowed) {
            assert result.data == [__schema: [queryType: [name: "Query"]]]
        } else {
            assert result.errors[0].errorType.toString() == "IntrospectionDisabled"
        }

        where:
        roles     | allowed
        ["USER"]  | false
        ["ADMIN"] | true
    }

    void "a schema printer built with introspection roles and no roles resolver is refused"() {
        given:
        GraphQLExecutionConfiguration configuration = new GraphQLExecutionConfiguration()
        configuration.introspection.roles = ["ADMIN"]

        when:
        new GraphQLSchemaController({ throw new IllegalStateException("not printed") } as io.micronaut.context.BeanProvider<GraphQL>,
                configuration, null)

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("graphql.execution.introspection.roles is set, but no bean finds the roles of a request's user")
    }

    private void start(Map<String, Object> properties) {
        context = ApplicationContext.run(["spec.name": GraphQLIntrospectionSpec.simpleName] + properties)
    }

    private ExecutionResult execute(String query, String roles = null) {
        def httpRequest = HttpRequest.POST("/graphql", "")
        if (roles != null) {
            httpRequest.header("X-Roles", roles)
        }
        return context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(query).httpRequest(httpRequest).build())
                .toCompletableFuture().join()
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLIntrospectionSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("type Query { hello: String }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query").dataFetcher("hello", { "world" } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    /**
     * Roles from a header, as an application without Micronaut Security might find them.
     */
    @Singleton
    @Requires(property = "spec.roles")
    static class HeaderRolesResolver implements GraphQLRolesResolver {

        static final AtomicInteger CALLS = new AtomicInteger()

        @Override
        Collection<String> roles(GraphQLRequest request, GraphQLContext context) {
            CALLS.incrementAndGet()
            String roles = request.httpRequest?.headers?.get("X-Roles")
            return roles == null ? null : roles.split(",").toList()
        }
    }

    /**
     * Roles from the context of the execution, as a resolver that reads the graphql-ws
     * connection's init payload finds them.
     */
    @Singleton
    @Requires(property = "spec.context-roles")
    static class ContextRolesResolver implements GraphQLRolesResolver {

        static final String KEY = "spec.roles"

        @Override
        Collection<String> roles(GraphQLRequest request, GraphQLContext context) {
            return context.get(KEY)
        }
    }

    /**
     * Gives the input a new context, without what the executor put in it.
     */
    @Singleton
    @Requires(property = "spec.name", value = "GraphQLIntrospectionSpec")
    @Requires(property = "spec.fresh-input")
    static class FreshInputCustomizer implements GraphQLExecutionInputCustomizer {

        static final AtomicInteger CALLS = new AtomicInteger()

        @Override
        Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                            MutableHttpResponse<String> httpResponse) {
            CALLS.incrementAndGet()
            return Publishers.just(ExecutionInput.newExecutionInput(executionInput.query)
                    .graphQLContext([(GraphQLRequest): executionInput.graphQLContext.get(GraphQLRequest)])
                    .build())
        }
    }

    @GraphQLApi
    @Requires(property = "spec.secured-api")
    static class SecuredApi {
        @Query
        @RolesAllowed("ADMIN")
        String audit() {
            return "clean"
        }
    }

    @GraphQLApi
    @Requires(property = "spec.open-api")
    @PermitAll
    static class OpenApi {
        @Query
        String open() {
            return "open"
        }
    }

    void "schema printer endpoint enforces introspection policy and @DenyAll works without roles resolver"() {
        given:
        def denyCtx = ApplicationContext.run(["spec.deny-api": true])

        expect:
        denyCtx.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("{ denied }").build())
                .toCompletableFuture().join()
                .errors*.message == ["Unauthorized"]

        cleanup:
        denyCtx.close()
    }

    void "SecuredDataFetcher memoizes roles per operation across multiple secured fields"() {
        given:
        def memoCtx = ApplicationContext.run(["spec.memo-api": true, "spec.roles": true])
        HeaderRolesResolver.CALLS.set(0)
        def httpRequest = HttpRequest.POST("/graphql", "").header("X-Roles", "ADMIN")

        when:
        def result = memoCtx.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("{ firstSecret secondSecret }").httpRequest(httpRequest).build())
                .toCompletableFuture().join()

        then:
        result.errors.isEmpty()
        result.getData() == [firstSecret: "one", secondSecret: "two"]
        HeaderRolesResolver.CALLS.get() == 1

        cleanup:
        memoCtx.close()
    }

    void "schema printer endpoint obeys introspection enabled and roles settings"() {
        when: "introspection is disabled"
        def disabledServer = ApplicationContext.run(io.micronaut.runtime.server.EmbeddedServer, [
                "spec.name": "GraphQLIntrospectionSpec",
                "graphql.schema.printer.enabled": "true",
                "graphql.execution.introspection.enabled": "false"
        ])
        def disabledClient = disabledServer.applicationContext.createBean(io.micronaut.http.client.HttpClient, disabledServer.URL)
        disabledClient.toBlocking().exchange(HttpRequest.GET("/graphql/schema"), String)

        then:
        def e = thrown(io.micronaut.http.client.exceptions.HttpClientResponseException)
        e.status == io.micronaut.http.HttpStatus.FORBIDDEN

        when: "introspection requires roles"
        def rolesServer = ApplicationContext.run(io.micronaut.runtime.server.EmbeddedServer, [
                "spec.name": "GraphQLIntrospectionSpec",
                "spec.roles": "true",
                "graphql.schema.printer.enabled": "true",
                "graphql.execution.introspection.roles": "ADMIN"
        ])
        def rolesClient = rolesServer.applicationContext.createBean(io.micronaut.http.client.HttpClient, rolesServer.URL)

        then:
        rolesClient.toBlocking().retrieve(HttpRequest.GET("/graphql/schema").header("X-Roles", "ADMIN"))
                .contains("type Query")

        when:
        rolesClient.toBlocking().exchange(HttpRequest.GET("/graphql/schema").header("X-Roles", "USER"), String)

        then:
        def forbidden = thrown(io.micronaut.http.client.exceptions.HttpClientResponseException)
        forbidden.status == io.micronaut.http.HttpStatus.FORBIDDEN

        cleanup:
        rolesServer?.close()
        disabledServer?.close()
    }

    @Singleton
    @Requires(property = "spec.deny-api")
    static class DenySchema implements io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer {
        @Override
        void configure(graphql.schema.idl.TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("type Query { denied: String }"))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.deny-api")
    static class DenyApi {
        @Query
        @jakarta.annotation.security.DenyAll
        String denied() {
            return "never"
        }
    }

    @Singleton
    @Requires(property = "spec.memo-api")
    static class MemoSchema implements io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer {
        @Override
        void configure(graphql.schema.idl.TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("type Query { firstSecret: String secondSecret: String }"))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.memo-api")
    static class MemoApi {
        @Query
        @RolesAllowed("ADMIN")
        String firstSecret() {
            return "one"
        }

        @Query
        @RolesAllowed("ADMIN")
        String secondSecret() {
            return "two"
        }
    }
}
