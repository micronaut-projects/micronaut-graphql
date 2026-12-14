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

class MultipartMixedParserSpec extends Specification {

    static final String BODY = '--graphql\r\nContent-Type: application/json\r\n\r\n{"data":{"name":"café"},"hasNext":true}\r\n' +
        '--graphql\r\nContent-Type: application/json\r\n\r\n{"incremental":[],"hasNext":false}\r\n--graphql--\r\n'

    static List<byte[]> split(byte[] bytes, int... at) {
        List<byte[]> chunks = []
        int from = 0
        for (int i : at) {
            chunks << Arrays.copyOfRange(bytes, from, i)
            from = i
        }
        chunks << Arrays.copyOfRange(bytes, from, bytes.length)
        chunks
    }

    @Unroll
    void "the parts are read whatever the chunks: #description"() {
        given:
        def parser = new MultipartMixedParser("graphql", 1024)
        byte[] bytes = BODY.getBytes(StandardCharsets.UTF_8)

        when:
        def payloads = chunks(bytes).collectMany { parser.feed(it) }

        then:
        payloads == ['{"data":{"name":"café"},"hasNext":true}', '{"incremental":[],"hasNext":false}']

        where:
        description                              | chunks
        "one chunk"                              | { byte[] b -> [b] }
        "a character split between its bytes"    | { byte[] b -> split(b, indexOf(b, 'é') + 1) }
        "a line ending split"                    | { byte[] b -> split(b, indexOf(b, '\r\n--graphql\r\nContent') + 1) }
        "a byte at a time"                       | { byte[] b -> (0..<b.length).collect { [b[it]] as byte[] } }
    }

    void "the limit applies to each part, however the parts are delivered"() {
        given:
        byte[] bytes = BODY.getBytes(StandardCharsets.UTF_8)
        int largestPart = 90 // each part, with its headers, is smaller than this but the two together are not

        expect: 'the two parts in one chunk'
        new MultipartMixedParser("graphql", largestPart).feed(bytes).size() == 2

        and: 'the two parts in separate chunks'
        def parser = new MultipartMixedParser("graphql", largestPart)
        split(bytes, indexOf(bytes, '--graphql\r\nContent-Type: application/json\r\n\r\n{"incremental"')).collectMany { parser.feed(it) }.size() == 2
    }

    void "a part over the limit fails, even before its end arrives"() {
        given:
        def parser = new MultipartMixedParser("graphql", 16)

        when:
        parser.feed('--graphql\r\nContent-Type: application/json\r\n\r\n{"data":'.getBytes(StandardCharsets.UTF_8))

        then:
        def e = thrown(IllegalStateException)
        e.message.contains("exceeds 16 bytes")
    }

    @Unroll
    void "a part exactly at the limit is read when the boundary after it is split after #split bytes"() {
        given:
        byte[] bytes = BODY.getBytes(StandardCharsets.UTF_8)
        int headerStart = indexOf(bytes, 'Content-Type')
        int nextBoundary = indexOf(bytes, '--graphql\r\nContent-Type: application/json\r\n\r\n{"incremental"')
        def parser = new MultipartMixedParser("graphql", nextBoundary - headerStart)

        expect: "the part is read whole in one chunk"
        new MultipartMixedParser("graphql", nextBoundary - headerStart).feed(bytes).size() == 2

        and: "the start of the boundary in the first chunk does not count toward the part"
        split(bytes, nextBoundary + split).collectMany { parser.feed(it) }.size() == 2

        where:
        split << (1..8)
    }

    void "a boundary line may end with transport padding"() {
        given:
        def parser = new MultipartMixedParser("graphql", 1024)

        expect:
        parser.feed(BODY.replace('--graphql\r\nContent', '--graphql \t\r\nContent').getBytes(StandardCharsets.UTF_8)).size() == 2
    }

    void "padding at the limit is read, and padding over it fails, whether the line break is split or not: #padding bytes, #layout"() {
        given:
        byte[] bytes = BODY.replace('--graphql\r\nContent', '--graphql' + (" " * padding) + '\r\nContent').getBytes(StandardCharsets.UTF_8)
        List<byte[]> chunks = layout == "one chunk" ? [bytes] : split(bytes, indexOf(bytes, '--graphql') + '--graphql'.length() + padding + 1)
        def parser = new MultipartMixedParser("graphql", 1024)

        when:
        int read
        String failure = null
        try {
            read = chunks.collectMany { parser.feed(it) }.size()
        } catch (IllegalStateException e) {
            failure = e.message
        }

        then:
        accepted ? read == 2 && failure == null : failure.contains("exceeds 1024 bytes")

        where:
        padding | layout                         | accepted
        1024    | "one chunk"                    | true
        1024    | "split between CR and LF"      | true
        1025    | "one chunk"                    | false
        1025    | "split between CR and LF"      | false
    }

    void "a boundary line that does not end is held to the limit"() {
        given:
        def parser = new MultipartMixedParser("graphql", 16)

        when: "the line after the boundary never ends"
        parser.feed("--graphql".getBytes(StandardCharsets.UTF_8))
        3.times { parser.feed((" " * 10).getBytes(StandardCharsets.UTF_8)) }

        then:
        def e = thrown(IllegalStateException)
        e.message.contains("exceeds 16 bytes")
    }

    void "a boundary line with more than padding after its boundary fails"() {
        given:
        def parser = new MultipartMixedParser("graphql", 1024)

        when:
        parser.feed('--graphqlx\r\nContent-Type: application/json\r\n\r\n{}\r\n'.getBytes(StandardCharsets.UTF_8))

        then:
        def e = thrown(IllegalStateException)
        e.message.contains("more after its boundary than transport padding")
    }

    void "the closing delimiter is read when its dashes are split"() {
        given:
        def parser = new MultipartMixedParser("graphql", 1024)
        byte[] bytes = BODY.getBytes(StandardCharsets.UTF_8)

        when:
        def payloads = split(bytes, indexOf(bytes, '--graphql--') + '--graphql-'.length()).collectMany { parser.feed(it) }

        then:
        payloads.size() == 2
    }

    static int indexOf(byte[] bytes, String text) {
        byte[] target = text.getBytes(StandardCharsets.UTF_8)
        for (int i = 0; i <= bytes.length - target.length; i++) {
            if (Arrays.equals(bytes, i, i + target.length, target, 0, target.length)) {
                return i
            }
        }
        throw new IllegalArgumentException(text)
    }
}
