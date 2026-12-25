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
package io.micronaut.graphql.client.transport

import io.micronaut.context.ApplicationContext
import io.micronaut.http.client.HttpClient
import io.micronaut.json.JsonMapper
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.time.Duration

class HttpGraphQLClientTransportSpec extends Specification {

    static final String NEXT = 'event: next\ndata: {"data":{"value":"a"}}\n\n'

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    void "a complete event ends a subscription while the service keeps the connection open: #chunks"() {
        given: "a service that sends the chunks, and nothing more"
        ServerSocket service = new ServerSocket(0)
        Thread.startVirtualThread {
            service.accept().withStreams { input, output ->
                String head = ""
                while (!head.endsWith("\r\n\r\n")) {
                    int next = input.read()
                    if (next == -1) {
                        return
                    }
                    head += (char) next
                }
                output << "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n"
                chunks.each { String chunk ->
                    byte[] bytes = chunk.getBytes("UTF-8")
                    output << Integer.toHexString(bytes.length) + "\r\n"
                    output.write(bytes)
                    output << "\r\n"
                    output.flush()
                    sleep(20)
                }
                // until the client closes the connection
                input.readAllBytes()
            }
        }
        HttpClient client = context.createBean(HttpClient, new URL("http://localhost:${service.localPort}"))
        def transport = new HttpGraphQLClientTransport(client, "/graphql", context.getBean(JsonMapper))

        expect:
        transport.executeSubscription(new GraphQLClientRequest("subscription { value }", null, Map.of(), Map.of()))
            .collectList().block(Duration.ofSeconds(5))*.get("data")*.get("value")*.stringValue == ["a"]

        cleanup:
        client?.close()
        service?.close()

        where:
        chunks << [
            [NEXT, "event: complete\ndata:\n\n"],
            [NEXT, "event: complete\n\n"],
            [NEXT + "event: complete\n\n" + NEXT],
            [(NEXT + "event:complete\n\n").replace("\n", "\r")],
            [NEXT.replace("\n", "\r\n") + "event: comp", "lete\r", "\n\r", "\n"]
        ]
    }

    void "a complete event without data is found in #description"() {
        given:
        def scanner = new CompleteEventScanner()

        expect:
        chunks.collect { scanner.scan(it.getBytes("UTF-8")) } == offsets

        where:
        description                              | chunks                                               || offsets
        "one chunk, before what follows it"      | [NEXT + "event: complete\n\nmore"]                   || [NEXT.length() + 17]
        "lines that end with carriage returns"   | ["event: complete\r\r"]                              || [17]
        "a line and a line ending that are split" | ["event: com", "plete\r", "\n\r", "\n"]             || [-1, -1, 2, -1]
        "a stream with a byte order mark"        | ["\uFEFFevent:complete\n\n"]                        || [19]
        "an event with a comment and an id"      | [": note\nevent: complete\n: note\nid: 1\n\n"]       || [37]
        "an event that names itself again"       | ["event: next\nevent: complete\n\n"]                 || [29]
        "no event with data"                     | ["event: complete\ndata:\n\n", "event: complete\ndata\n\n"] || [-1, -1]
        "no event with another name"             | ["event: completed\n\n", "event: complete\nevent: next\n\n", "event: complete\nevent\n\n"] || [-1, -1, -1]
        "no other field"                         | ["events: complete\n\n", " event: complete\n\n", ": event: complete\n\n"] || [-1, -1, -1]
        "no event that is not ended"             | ["event: complete\n"]                                || [-1]
        "no data that reads like it"             | ["data: event: complete\n\n"]                        || [-1]
        "no name that is cut to the length kept" | ["event: complete" + "x".repeat(100) + "\n\n"]       || [-1]
    }
}
