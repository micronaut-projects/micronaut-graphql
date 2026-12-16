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
package io.micronaut.graphql.binding

import io.micronaut.context.ApplicationContext
import io.micronaut.core.propagation.PropagatedContextConfiguration
import io.micronaut.core.type.Argument
import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Hooks
import spock.lang.Specification

import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

/**
 * The resolvers of {@link ResolverContextPropagationSpec}, with scoped-value propagation, in an
 * application of its own: an application that propagates with thread locals must not run beside it.
 * Micronaut Reactor propagates the context into Reactor's with a thread-local scope, so it is
 * turned off, as is the hook that an application started before this one enabled.
 */
class ResolverScopedValuePropagationSpec extends Specification {

    void "resolvers see the request they started in with scoped-value propagation"() {
        given:
        Hooks.disableAutomaticContextPropagation()
        EmbeddedServer scoped = ApplicationContext.run(EmbeddedServer, ["spec.name": ResolverContextPropagationSpec.SPEC,
                "micronaut.propagation": "SCOPED_VALUE", "reactor.enable-automatic-context-propagation": false])
        // the JDK's client, as the reactive client binds the propagated context to the calling thread
        HttpClient client = HttpClient.newHttpClient()

        when:
        String body = client.send(HttpRequest.newBuilder(scoped.URI.resolve("/graphql"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString('{"query":"{ parent { offloaded inline batched } }"}'))
                .build(), HttpResponse.BodyHandlers.ofString()).body()
        Map<String, Object> response = scoped.applicationContext.getBean(JsonMapper).readValue(body, Argument.mapOf(String, Object))

        then:
        PropagatedContextConfiguration.get() == PropagatedContextConfiguration.Mode.SCOPED_VALUE
        response.errors == null
        response.data == [parent: [offloaded: "/graphql", inline: "/graphql", batched: "/graphql"]]

        cleanup:
        client?.close()
        scoped?.close()
        PropagatedContextConfiguration.reset()
    }
}
