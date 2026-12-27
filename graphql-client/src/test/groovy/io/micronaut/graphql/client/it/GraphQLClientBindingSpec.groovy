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
package io.micronaut.graphql.client.it

import io.micronaut.context.ApplicationContext
import io.micronaut.http.client.exceptions.ReadTimeoutException
import io.micronaut.runtime.server.EmbeddedServer
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration

class GraphQLClientBindingSpec extends Specification {

    @Shared
    @AutoCleanup
    EmbeddedServer server = ApplicationContext.run(EmbeddedServer, ['spec.name': 'GraphQLClientBindingSpec'])

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run([
        'spec.name'                           : 'GraphQLClientBindingSpec',
        'micronaut.http.services.bindings.url': server.URL.toString()])

    void "a filter bound to the interface applies to its requests"() {
        expect:
        context.getBean(FirstBoundClient).seen() == "first"
    }

    void "two clients of one service each get only their own filter"() {
        expect:
        context.getBean(FirstBoundClient).seen() == "first"
        context.getBean(SecondBoundClient).seen() == "second"
        context.getBean(FirstBoundClient).seen() == "first"
    }

    void "a filter bound to a method applies to that method alone"() {
        given:
        MethodBoundClient client = context.getBean(MethodBoundClient)

        expect:
        client.plain() == ""
        client.bound() == "first"
        client.plain() == ""
    }

    void "a @Client beside @GraphQLClient configures the HTTP client of the service that @GraphQLClient names"() {
        given:
        PrefixedClient client = context.getBean(PrefixedClient)

        expect: "its path is a prefix, on the interface or on a method"
        client.seen() == "first"
        client.elsewhere() == "elsewhere first"
    }

    void "the configuration class of a client configures its HTTP client"() {
        when:
        context.getBean(ImpatientClient).seen()

        then:
        thrown(ReadTimeoutException)
    }

    void "a @Client beside @GraphQLClient keeps the configuration class of @GraphQLClient"() {
        when:
        context.getBean(ImpatientPlaintextClient).seen()

        then:
        thrown(ReadTimeoutException)
    }

    void "a filter bound to a client applies to its subscriptions over server-sent events"() {
        expect:
        context.getBean(BoundSseClient).seen().collectList().block(Duration.ofSeconds(10)) == ["first"]
    }

    void "a filter bound to one method keeps the subscriptions of a client on one connection"() {
        given:
        SharedSocketClient client = context.getBean(SharedSocketClient)
        CannedWebSocket service = server.applicationContext.getBean(CannedWebSocket)
        service.resetTracking(0)

        when:
        Flux.zip(client.plain("multiplex-a"), client.bound("multiplex-b")).blockFirst(Duration.ofSeconds(10))

        then:
        service.connections == 1
    }

    void "clients with different configuration classes do not share a connection"() {
        given:
        ApplicationContext fresh = ApplicationContext.run(properties())
        SharedSocketClient shared = fresh.getBean(SharedSocketClient)
        ConfiguredSocketClient configured = fresh.getBean(ConfiguredSocketClient)
        CannedWebSocket service = server.applicationContext.getBean(CannedWebSocket)
        service.resetTracking(0)

        when:
        Flux.zip(shared.plain("multiplex-a"), configured.plain("multiplex-b")).blockFirst(Duration.ofSeconds(10))

        then:
        service.connections == 2

        cleanup:
        fresh?.close()
    }

    void "the HTTP client's own advice does not run, so the registry is asked once for the client of a method"() {
        given: "a context in which no method has been called"
        ApplicationContext fresh = ApplicationContext.run(properties())
        FirstBoundClient client = fresh.getBean(FirstBoundClient)
        RegistryRecorder registry = fresh.getBean(RegistryRecorder)

        when:
        client.seen()

        then:
        registry.requests == 1

        when:
        client.seen()
        client.seen()

        then:
        registry.requests == 1

        cleanup:
        fresh?.close()
    }

    private Map<String, Object> properties() {
        ['spec.name': 'GraphQLClientBindingSpec', 'micronaut.http.services.bindings.url': server.URL.toString()]
    }
}
