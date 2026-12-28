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
package io.micronaut.graphql.docs

import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.core.type.Argument
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.Specification

/**
 * What the page on moving from Micronaut GraphQL Tools says about the traps.
 */
class MigrationTest extends Specification {

    void "a directive that reads what the fetcher returns reads a future"() {
        when:
        Map data = data([:], '{ shout shoutBeforeMoving }')

        then:
        data.shout == 'HELLO'
        data.shoutBeforeMoving.startsWith('JAVA.UTIL.CONCURRENT.COMPLETABLEFUTURE@')
    }

    void "an asynchronous method runs on the event loop unless it says where"() {
        when:
        Map data = data([:], '{ resolverThread blockingResolverThread }')

        then:
        onEventLoop(data.resolverThread)
        !onEventLoop(data.blockingResolverThread)
    }

    void "with a timeout the operation starts off the event loop"() {
        expect:
        !onEventLoop(data(['graphql.execution.timeout': '10s'], '{ resolverThread }').resolverThread)
    }

    void "a schema that cannot be built fails every request"() {
        when:
        data(['spec.unregistered-scalar': true], '{ shout }')

        then:
        HttpClientResponseException e = thrown()
        e.status == HttpStatus.INTERNAL_SERVER_ERROR
    }

    void "with the check it stops the start"() {
        when:
        ApplicationContext.run(['spec.unregistered-scalar': true, 'spec.name': 'SchemaCheckTest']).close()

        then:
        thrown(BeanInstantiationException)
    }

    private static boolean onEventLoop(String thread) {
        thread.toLowerCase(Locale.ROOT).contains('eventloop')
    }

    private static Map data(Map<String, Object> properties, String query) {
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, properties)
        HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)
        try {
            return client.toBlocking().retrieve(HttpRequest.POST('/graphql', [query: query]),
                    Argument.mapOf(String, Object)).data as Map
        } finally {
            client.close()
            server.close()
        }
    }
}
