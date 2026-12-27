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

import graphql.ExecutionResult
import io.micronaut.graphql.micrometer.GraphQLMetricsInstrumentation
import io.micronaut.graphql.ws.GraphQLWsOriginFilter
import io.micronaut.http.sse.Event
import io.micronaut.json.JsonMapper
import reactor.core.publisher.Flux
import spock.lang.Specification

import java.time.Duration

class Phase2RemediationSpec extends Specification {

    void "origin filter rejects userinfo, path, query, fragment, and invalid IPv4 octets"() {
        expect:
        !GraphQLWsOriginFilter.sameOrigin("https://user@example.com", "example.com", true)
        !GraphQLWsOriginFilter.sameOrigin("https://example.com/path", "example.com", true)
        !GraphQLWsOriginFilter.sameOrigin("https://example.com?a=1", "example.com", true)
        !GraphQLWsOriginFilter.sameOrigin("https://example.com#frag", "example.com", true)
        !GraphQLWsOriginFilter.sameOrigin("http://127.0.0.999:8080", "127.0.0.999:8080", false)
        GraphQLWsOriginFilter.sameOrigin("http://127.0.0.1:8080", "127.0.0.1:8080", false)
    }

    void "metrics errorType never returns empty string for anonymous Throwable"() {
        given:
        Throwable anon = new RuntimeException("boom") {}

        expect:
        GraphQLMetricsInstrumentation.errorType(anon) == "RuntimeException"
    }

    void "stream writer emits no keep-alive after complete and none for single-result SSE"() {
        given:
        def writer = new GraphQLStreamWriter(new JacksonGraphQLJsonSerializer(JsonMapper.createDefault()), new GraphQLExecutionConfiguration())
        def single = ExecutionResult.newExecutionResult().data([hello: "world"]).build()

        when:
        List<Event<String>> singleEvents = writer.events(single, Duration.ofMillis(10)).collectList().block(Duration.ofSeconds(2))

        then:
        singleEvents.size() == 2
        singleEvents[0].name == "next"
        singleEvents[1].name == "complete"

        when:
        def stream = ExecutionResult.newExecutionResult().data(Flux.just(single)).build()
        List<Event<String>> streamEvents = writer.events(stream, Duration.ofMillis(10)).collectList().block(Duration.ofSeconds(2))

        then:
        streamEvents.last().name == "complete"
    }
}
