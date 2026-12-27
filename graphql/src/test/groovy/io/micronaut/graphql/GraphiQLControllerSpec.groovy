/*
 * Copyright 2017-2019 original authors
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

import graphql.GraphQL
import graphql.schema.GraphQLSchema
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.env.Environment
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.core.util.StringUtils
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.Specification

import static io.micronaut.http.MediaType.TEXT_HTML

/**
 * @author Marcel Overdijk
 * @since 1.0
 */
class GraphiQLControllerSpec extends Specification {

    void "test simple get"() {
        given:
        EmbeddedServer embeddedServer = ApplicationContext.run(
                EmbeddedServer,
                ["spec.name"       : GraphiQLControllerSpec.simpleName,
                 "graphql.graphiql.enabled": true],
                Environment.TEST)
        HttpClient client = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.getURL())

        when:
        HttpResponse response = client.toBlocking().exchange(HttpRequest.GET("/graphiql"), String)

        then:
        response.status() == HttpStatus.OK
        response.contentType.get().toString() == TEXT_HTML + ";charset=UTF-8"
        response.body().contains("'X-GraphiQL-Version': '${GraphQLConfiguration.GraphiQLConfiguration.DEFAULT_VERSION}'")

        cleanup:
        embeddedServer.close()
    }

    void "test simple get with context path"() {
        given:
        EmbeddedServer embeddedServer = ApplicationContext.run(
                EmbeddedServer,
                ["spec.name"       : GraphiQLControllerSpec.simpleName,
                 "micronaut.server.context-path": "/test",
                 "graphql.graphiql.enabled": true],
                Environment.TEST)
        HttpClient client = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.getURL())

        when:
        HttpResponse response = client.toBlocking().exchange(HttpRequest.GET("/test/graphiql"), String)

        then:
        response.status() == HttpStatus.OK
        response.contentType.get().toString() == TEXT_HTML + ";charset=UTF-8"
        response.body().contains("'X-GraphiQL-Version': '${GraphQLConfiguration.GraphiQLConfiguration.DEFAULT_VERSION}'")

        cleanup:
        embeddedServer.close()
    }

    void "test page title and paths are escaped in rendered template"() {
        given:
        EmbeddedServer embeddedServer = ApplicationContext.run(
                EmbeddedServer,
                ["spec.name"                  : GraphiQLControllerSpec.simpleName,
                 "graphql.graphiql.enabled"   : true,
                 "graphql.graphiql.page-title": "<script>alert(1)</script>",
                 "graphql.path"               : "/graphql';alert(1);//"],
                Environment.TEST)
        HttpClient client = embeddedServer.applicationContext.createBean(HttpClient, embeddedServer.getURL())

        when:
        String body = client.toBlocking().retrieve(HttpRequest.GET("/graphiql"), String)

        then:
        body.contains("<title>&lt;script&gt;alert(1)&lt;/script&gt;</title>")
        !body.contains("<title><script>alert(1)</script></title>")
        body.contains("/graphql\\';alert(1);//")
        body.contains("react@18.3.1/umd/react.production.min.js")
        body.contains("integrity=\"sha384-")

        cleanup:
        embeddedServer.close()
    }

    void "the page is given the paths with a leading slash, which their routes have, when they are configured without one"() {
        given:
        ApplicationContext context = ApplicationContext.run(
                ["spec.name"                 : GraphiQLControllerSpec.simpleName,
                 "graphql.path"              : "api/graphql",
                 "graphql.graphiql.enabled"  : true,
                 "graphql.graphiql.path"     : "tools/graphiql",
                 "graphql.graphql-ws.enabled": true,
                 "graphql.graphql-ws.path"   : "api/subscriptions"],
                Environment.TEST)

        when:
        String page = context.getBean(GraphiQLController).get()

        then:
        page.contains("pathToService() + '/api/graphql'")
        page.contains("graphiqlPath = '/tools/graphiql'")
        page.contains("graphqlWsPath = '/api/subscriptions'")

        cleanup:
        context.close()
    }

    void "the page subscribes over graphql-ws only when it is enabled: #properties"() {
        given:
        ApplicationContext context = ApplicationContext.run(
                ["spec.name"               : GraphiQLControllerSpec.simpleName,
                 "graphql.graphiql.enabled": true] + properties,
                Environment.TEST)

        when:
        String page = context.getBean(GraphiQLController).get()

        then:
        page.contains("graphqlWsPath = '${path}'")
        page.contains("if (graphqlWsPath)")
        page.contains("subscriptionUrl")

        cleanup:
        context.close()

        where:
        properties                              | path
        ["graphql.graphql-ws.enabled": "true"]  | "/graphql-ws"
        ["graphql.graphql-ws.enabled": "false"] | ""
        [:]                                     | ""
    }

    void "a GraphiQL version that is not an npm version or tag is rejected: #property=#version"() {
        given:
        ApplicationContext context = ApplicationContext.run(
                ["spec.name"               : GraphiQLControllerSpec.simpleName,
                 "graphql.graphiql.enabled": true,
                 (property)                : version],
                Environment.TEST)

        when:
        context.getBean(GraphiQLController).get()

        then:
        ConfigurationException e = thrown()
        e.message.contains(property + " must be an npm version or tag")

        cleanup:
        context.close()

        where:
        property                                  | version
        "graphql.graphiql.version"                | "3.0.6/../../evil@1.0.0"
        "graphql.graphiql.version"                | '3.0.6" onload="alert(1)'
        "graphql.graphiql.explorer-plugin-version" | "0.3.5/dist/../../../evil@1"
    }

    void "an npm tag is accepted as a GraphiQL version"() {
        given:
        ApplicationContext context = ApplicationContext.run(
                ["spec.name"               : GraphiQLControllerSpec.simpleName,
                 "graphql.graphiql.enabled": true,
                 "graphql.graphiql.version": "4.0.0-beta.1"],
                Environment.TEST)

        expect:
        context.getBean(GraphiQLController).get().contains("graphiql@4.0.0-beta.1/graphiql.min.js")

        cleanup:
        context.close()
    }

    void "a custom template with a placeholder that no parameter resolves fails with the placeholder's name"() {
        given:
        ApplicationContext context = ApplicationContext.run(
                ["spec.name"                     : GraphiQLControllerSpec.simpleName,
                 "graphql.graphiql.enabled"      : true,
                 "graphql.graphiql.template-path": "classpath:graphiql/missing-parameter.html"],
                Environment.TEST)

        when:
        context.getBean(GraphiQLController).get()

        then:
        ConfigurationException e = thrown()
        e.message.contains("unknownParameter")

        cleanup:
        context.close()
    }

    void "a custom template whose placeholders all resolve is served with them replaced"() {
        given:
        ApplicationContext context = ApplicationContext.run(
                ["spec.name"                                        : GraphiQLControllerSpec.simpleName,
                 "graphql.graphiql.enabled"                         : true,
                 "graphql.graphiql.template-path"                   : "classpath:graphiql/missing-parameter.html",
                 "graphql.graphiql.template-parameters.unknownParameter": "resolved"],
                Environment.TEST)

        expect:
        context.getBean(GraphiQLController).get() == "<html><head><title>GraphiQL</title></head><body>/graphql resolved</body></html>\n"

        cleanup:
        context.close()
    }

    @Factory
    static class GraphQLFactory {

        @Bean
        @Singleton
        @Requires(property = "spec.name", value = "GraphiQLControllerSpec")
        GraphQL graphQL() {
            def schema = GraphQLSchema.newSchema().build()
            GraphQL.newGraphQL(schema).build()
        }
    }
}
