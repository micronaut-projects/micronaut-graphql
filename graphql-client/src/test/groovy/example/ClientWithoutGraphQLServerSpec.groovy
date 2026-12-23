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
package example

import graphql.GraphQL
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.InputValue
import io.micronaut.graphql.client.GraphQLClientConfiguration
import io.micronaut.graphql.client.it.LibraryApi
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Specification

import java.time.Duration

/**
 * The client in an application that has the server module, micronaut-graphql, on its classpath,
 * but serves no GraphQL.
 */
class ClientWithoutGraphQLServerSpec extends Specification {

    void "the client works #condition"() {
        given:
        EmbeddedServer server = ApplicationContext.builder(properties + ["graphql.client.max-buffered-events": 7])
            .beansPredicate { withApi || !it.beanDefinitionName.contains(LibraryApi.simpleName) }
            .run(EmbeddedServer)
        ApplicationContext context = server.applicationContext

        expect: "no beans of the server"
        !context.containsBean(GraphQL)
        !context.containsBean(GraphQLExecutor)

        when:
        ApplicationClient client = context.getBean(ApplicationClient)

        then: "it sends queries, with the input values of the annotations module"
        client.send("variables", new ApplicationClient.BookPatch(InputValue.of("Matter"), InputValue.nullValue())) ==
            [kind: "variables", input: [title: "Matter", subtitle: null]]

        and: "it subscribes over a WebSocket"
        client.values("reconnect").collectList().block(Duration.ofSeconds(10)) == ["recovered"]

        and: "it is configured"
        context.getBean(GraphQLClientConfiguration).maxBufferedEvents == 7

        cleanup:
        server.close()

        where:
        condition                      | withApi | properties
        "without a GraphQL bean"       | false   | [:]
        "with graphql.enabled = false" | true    | ["graphql.enabled": false]
    }
}
