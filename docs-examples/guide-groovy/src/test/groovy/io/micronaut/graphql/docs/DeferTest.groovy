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

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.http.HttpHeaders
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpResponse
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.json.JsonMapper
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

import java.nio.charset.StandardCharsets

@MicronautTest
@Property(name = "graphql.execution.incremental.enabled", value = "true")
class DeferTest extends Specification {

    static final String QUERY = '{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }'

    @Inject
    GraphQLTester tester

    static final String DELIMITER = "\r\n---\r\n"
    static final String CLOSE_DELIMITER = "\r\n-----\r\n"
    static final String PART_HEADERS = "Content-Type: application/json; charset=utf-8\r\n\r\n"

    @Inject
    @Client("/")
    HttpClient client

    @Inject
    JsonMapper jsonMapper

    void "a deferred fragment is delivered after the initial result"() {
        when:
        // tag::defer[]
        List<GraphQLTester.Response> responses = tester
            .document('{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }')
            .executeIncremental() // <1>
            .take(2)
        responses[0].path("book.title").entity(String).isEqualTo("Excession") // <2>
        Map<String, Object> payload = responses[1].toMap() // <3>
        // end::defer[]

        then:
        payload == [incremental: [[path: ["book"], label: "author", data: [author: [name: "Iain M. Banks"]]]], hasNext: false]
    }

    void "an HTTP client that accepts multipart/mixed receives the payloads as parts"() {
        when:
        HttpResponse<byte[]> response = client.toBlocking().exchange(HttpRequest.POST("/graphql", [query: QUERY])
            .header(HttpHeaders.ACCEPT, "multipart/mixed;deferSpec=20220824, application/json"), byte[])
        String body = new String(response.body(), StandardCharsets.UTF_8)

        then:
        response.header(HttpHeaders.CONTENT_TYPE) == 'multipart/mixed; boundary="-"; deferSpec=20220824'

        and: "the framing: a delimiter line before each part, and the close delimiter line after the last"
        body.startsWith(DELIMITER)
        body.endsWith(CLOSE_DELIMITER)
        List<String> parts = body.substring(DELIMITER.length(), body.length() - CLOSE_DELIMITER.length()).split(DELIMITER) as List<String>
        parts.size() == 2
        parts.every { it.startsWith(PART_HEADERS) }

        and: "the JSON of each part, as objects"
        parts.collect { jsonMapper.readValue(it.substring(PART_HEADERS.length()), Map) } == [
            [data: [book: [title: "Excession"]], hasNext: true],
            [incremental: [[path: ["book"], label: "author", data: [author: [name: "Iain M. Banks"]]]], hasNext: false],
        ]
    }

    void "an HTTP client that does not accept multipart/mixed is refused"() {
        when:
        client.toBlocking().exchange(HttpRequest.POST("/graphql", [query: QUERY])
            .header(HttpHeaders.ACCEPT, "application/json"), String)

        then:
        HttpClientResponseException e = thrown()
        e.code() == 406
    }
}
