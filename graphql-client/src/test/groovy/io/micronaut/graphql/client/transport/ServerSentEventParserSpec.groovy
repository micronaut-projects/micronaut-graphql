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

import spock.lang.Specification
import spock.lang.Unroll

import java.nio.charset.StandardCharsets

class ServerSentEventParserSpec extends Specification {

    @Unroll
    void "events are read whatever the line endings and the chunks: #description"() {
        given:
        def parser = new ServerSentEventParser()

        when:
        def events = chunks.collectMany { parser.feed(it.getBytes(StandardCharsets.UTF_8)) }

        then:
        events.collect { [it.name(), it.data()] } == [["next", '{"a":1}'], ["complete", ""]]

        where:
        description                        | chunks
        "line feeds"                       | ["event: next\ndata: {\"a\":1}\n\nevent: complete\ndata:\n\n"]
        "carriage returns"                 | ["event: next\rdata: {\"a\":1}\r\revent: complete\rdata:\r\r"]
        "carriage returns and line feeds"  | ["event: next\r\ndata: {\"a\":1}\r\n\r\nevent: complete\r\ndata:\r\n\r\n"]
        "a line ending split"              | ["event: next\r", "\ndata: {\"a\":1}\r", "\n\r", "\nevent: complete\r\ndata:\r\n\r", "\n"]
        "a blank line split"               | ["event: next\ndata: {\"a\":1}\n", "\nevent: complete\ndata:\n", "\n"]
        "a byte at a time"                 | "event: next\r\ndata: {\"a\":1}\r\n\r\nevent: complete\r\ndata:\r\n\r\n".collect { it }
        "comments and a byte order mark"   | ["\uFEFF: keep-alive\n\nevent: next\n: note\ndata: {\"a\":1}\n\n:\n\nevent: complete\ndata:\n\n"]
    }

    void "a character split between chunks is read whole"() {
        given:
        def parser = new ServerSentEventParser()
        byte[] bytes = "event: next\ndata: café\n\n".getBytes(StandardCharsets.UTF_8)
        int split = bytes.length - 3 // inside the two bytes of é

        when:
        def events = parser.feed(Arrays.copyOfRange(bytes, 0, split)) + parser.feed(Arrays.copyOfRange(bytes, split, bytes.length))

        then:
        events*.data() == ["café"]
    }

    void "the lines of data are joined with line feeds, and an event without data is not dispatched"() {
        given:
        def parser = new ServerSentEventParser()

        expect:
        parser.feed("event: next\ndata: a\ndata:\ndata: b\n\nevent: nothing\n\n".getBytes(StandardCharsets.UTF_8))
                .collect { [it.name(), it.data()] } == [["next", "a\n\nb"]]
    }

    void "an event that the stream ends in the middle of is discarded"() {
        given:
        def parser = new ServerSentEventParser()

        expect:
        parser.feed("event: next\ndata: {\"a\":1}\n".getBytes(StandardCharsets.UTF_8)).isEmpty()
    }

    @Unroll
    void "the bytes of an event are bounded: #description"() {
        given:
        def parser = new ServerSentEventParser(64)

        when:
        chunks.each { parser.feed(it.getBytes(StandardCharsets.UTF_8)) }

        then:
        IllegalStateException e = thrown()
        e.message == "A server-sent event of the GraphQL subscription is longer than 64 bytes, the maximum that" +
            " graphql.client.max-event-size sets"

        where:
        description                | chunks
        "a line without an end"    | ["event: next\ndata: ", "x" * 40, "x" * 40]
        "a comment without an end" | [": " + "x" * 100]
        "lines of data"            | ["event: next\n"] + (1..10).collect { "data: 0123456789\n" }
    }

    void "the bytes of the events of a stream are bounded one event at a time"() {
        given:
        def parser = new ServerSentEventParser(64)

        expect:
        (1..100).collectMany { parser.feed("event: next\ndata: 0123456789\n\n".getBytes(StandardCharsets.UTF_8)) }.size() == 100
    }

    @Unroll
    void "every line of an event counts toward its bytes, whatever their order: #description"() {
        given:
        def parser = new ServerSentEventParser(64)

        when:
        def events = parser.feed(stream.getBytes(StandardCharsets.UTF_8))

        then:
        events*.name() == ["next"]

        when:
        new ServerSentEventParser(64).feed(stream.replace("x" * 41, "x" * 42).getBytes(StandardCharsets.UTF_8))

        then:
        IllegalStateException e = thrown()
        e.message.startsWith("A server-sent event of the GraphQL subscription is longer than 64 bytes")

        where: "the lines of each event are 64 bytes long, without their line breaks"
        description        | stream
        "the name first"   | "event: next\n: note\ndata: " + "x" * 41 + "\n\n"
        "the data first"   | "data: " + "x" * 41 + "\n: note\nevent: next\n\n"
        "the comment last" | "data: " + "x" * 41 + "\nevent: next\n: note\n\n"
    }

    void "a large event line shrinks the internal line buffer afterwards"() {
        given:
        def parser = new ServerSentEventParser()
        String bigLine = "data: " + "a" * 8192 + "\n\n"
        String smallLine = "data: ok\n\n"

        when:
        def first = parser.feed(bigLine.getBytes(StandardCharsets.UTF_8))
        def second = parser.feed(smallLine.getBytes(StandardCharsets.UTF_8))

        then:
        first.size() == 1
        first[0].data().length() == 8192
        second*.data() == ["ok"]
    }
}
