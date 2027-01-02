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
import io.micronaut.json.JsonMapper
import io.micronaut.json.tree.JsonNode
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Timeout
import spock.lang.Unroll

class GraphQLResponsesSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    @Shared
    JsonMapper jsonMapper = context.getBean(JsonMapper)

    JsonNode node(String json) {
        jsonMapper.readValue(json, JsonNode)
    }

    Map<String, Object> map(JsonNode node) {
        jsonMapper.readValueFromTree(node, Map)
    }

    @Unroll
    void "a deferred fragment that failed, with data of null, leaves the object at #path as it was"() {
        given:
        Map<String, Object> accumulated = [:]
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated, node('{"data":{"birthday":{"day":1}},"hasNext":true}'))

        when: "the non-null month of one fragment fails, and another fragment arrives after it"
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated,
            node('{"incremental":[{"data":null,"path":' + path + ',"errors":[{"message":"month"}]}],"hasNext":true}'))
        JsonNode merged = GraphQLResponses.mergeIncremental(jsonMapper, accumulated,
            node('{"incremental":[{"data":{"year":2022},"path":["birthday"]}],"hasNext":false}'))

        then:
        map(merged).data == [birthday: [day: 1, year: 2022]]
        map(merged).errors*.message == ["month"]

        where:
        path << ['["birthday"]', '[]']
    }

    @Unroll
    void "a deferred fragment adds its fields to the elements of a list that arrived before: #description"() {
        given:
        Map<String, Object> accumulated = [:]
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated, node('{"data":{"books":' + initial + '},"hasNext":true}'))

        when:
        JsonNode merged = GraphQLResponses.mergeIncremental(jsonMapper, accumulated,
            node('{"incremental":[{"data":{"books":' + deferred + '},"path":[]}],"hasNext":false}'))

        then:
        map(merged).data.books == books

        where:
        description         | initial                      | deferred                          | books
        "objects"           | '[{"id":1},{"id":2}]'        | '[{"title":"A"},{"title":"B"}]'   | [[id: 1, title: "A"], [id: 2, title: "B"]]
        "a list of lists"   | '[[{"id":1}],[{"id":2}]]'    | '[[{"title":"A"}],[{"title":"B"}]]' | [[[id: 1, title: "A"]], [[id: 2, title: "B"]]]
        "a null element"    | '[{"id":1},null]'            | '[{"title":"A"},null]'            | [[id: 1, title: "A"], null]
        "scalars"           | '["a","b"]'                  | '["a","b"]'                       | ["a", "b"]
    }

    void "payloads are merged through objects and lists up to 64 levels deep, and fail beyond"() {
        given:
        Map<String, Object> accumulated = [:]
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated, response(nested(depth, "first"), true))

        when:
        def merged = GraphQLResponses.mergeIncremental(jsonMapper, accumulated, response(nested(depth, "late"), false))

        then: "each object has the fields of both payloads, and the innermost value is that of the later one"
        map(merged).data == nested(depth, "late", "first", "late")

        when: "both have one level more"
        accumulated = [:]
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated, response(nested(depth + 1, "first"), true))
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated, response(nested(depth + 1, "late"), false))

        then:
        IllegalStateException e = thrown()
        e.message == "Incremental GraphQL response exceeded maximum nesting depth of 64"

        where:
        depth = 64
    }

    private JsonNode response(Map<String, Object> data, boolean hasNext) {
        jsonMapper.writeValueToTree(hasNext ? [data: data, hasNext: true] : [incremental: [[data: data, path: []]], hasNext: false])
    }

    /**
     * @return objects and lists in turns, down to a value at the depth, where each object has the fields
     */
    private static Map<String, Object> nested(int depth, String value, String... fields = [value]) {
        Object nested = value
        for (int level = depth - 1; level >= 0; level--) {
            nested = level % 2 == 0 ? [in: nested] + fields.collectEntries { [it, level] } : [nested]
        }
        return nested as Map<String, Object>
    }

    @Unroll
    void "a @stream payload puts its items at the index its path ends with: #description"() {
        given:
        Map<String, Object> accumulated = [:]
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated, node('{"data":{"shelf":{"books":["a"]}},"hasNext":true}'))

        when:
        JsonNode merged = GraphQLResponses.mergeIncremental(jsonMapper, accumulated, node(patch))

        then:
        map(merged).data.shelf.books == books

        where:
        description              | patch                                                                              | books
        "after the first item"   | '{"incremental":[{"items":["b","c"],"path":["shelf","books",1]}],"hasNext":true}' | ["a", "b", "c"]
        "an item delivered again" | '{"incremental":[{"items":["a2","b"],"path":["shelf","books",0]}],"hasNext":true}' | ["a2", "b"]
        "a path to the list"     | '{"incremental":[{"items":["b"],"path":["shelf","books"]}],"hasNext":true}'       | ["a", "b"]
    }

    void "a @stream payload whose index is past the end of the list fails, rather than fill the gap"() {
        given:
        Map<String, Object> accumulated = [:]
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated, node('{"data":{"shelf":{"books":["a"]}},"hasNext":true}'))

        when:
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated,
            node('{"incremental":[{"items":["b"],"path":["shelf","books",2000000000]}],"hasNext":true}'))

        then:
        def e = thrown(IllegalStateException)
        e.message.contains("index 2000000000 of a list of 1 items")
        accumulated.data.shelf.books == ["a"]
    }

    @Unroll
    void "a @stream payload whose index is not an index of the list leaves it unchanged: #index"() {
        given:
        Map<String, Object> accumulated = [:]
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated, node('{"data":{"shelf":{"books":["a","b"]}},"hasNext":true}'))

        when:
        String failure = null
        try {
            GraphQLResponses.mergeIncremental(jsonMapper, accumulated,
                node('{"incremental":[{"items":["x"],"path":["shelf","books",' + index + ']}],"hasNext":true}'))
        } catch (IllegalStateException e) {
            failure = e.message
        }

        then: "no item of the list is overwritten, and an index past its end fails"
        accumulated.data.shelf.books == ["a", "b"]
        pastEnd ? failure.contains("which would leave a gap") : failure == null

        where:
        index                    | pastEnd
        "4294967296"             | true
        "4294967297"             | true
        "18446744073709551616"   | true
        "1.5"                    | false
        "10000000000.5"          | false
        "10000000000.0"          | true
        "-1"                     | false
        "-4294967295"            | false
    }

    @Unroll
    @Timeout(2)
    void "the index that the number #number gives is #index"() {
        expect:
        GraphQLResponses.exactIndex(number) == index

        where:
        number                                  | index
        7                                       | 7
        -7L                                     | -1
        5_000_000_000L                          | 2147483648L
        7.0d                                    | 7
        7.5d                                    | -1
        Double.POSITIVE_INFINITY                | -1
        BigInteger.TWO                          | 2
        BigInteger.TEN.pow(30)                  | 2147483648L
        new BigDecimal("0")                     | 0
        new BigDecimal("0e20000000")            | 0
        new BigDecimal("7.000")                 | 7
        new BigDecimal("7.001")                 | -1
        new BigDecimal("0.7")                   | -1
        new BigDecimal("-7")                    | -1
        new BigDecimal("7e2")                   | 700
        new BigDecimal("2147483647")            | 2147483647
        new BigDecimal("2147483648")            | 2147483648L
        new BigDecimal("9999999999")            | 2147483648L
        new BigDecimal("10000000000.0")         | 2147483648L
        new BigDecimal("10000000000.5")         | -1
        new BigDecimal("1" * 300 + ".5")        | -1
        new BigDecimal("-10000000000.5")        | -1
        10000000000.5d                          | -1
        new BigDecimal("1e20000000")            | 2147483648L
        new BigDecimal("-1e20000000")           | -1
        new BigDecimal("1e-20000000")           | -1
    }

    void "a @stream payload for a list in a list resolves the parent list"() {
        given:
        Map<String, Object> accumulated = [:]
        GraphQLResponses.mergeIncremental(jsonMapper, accumulated, node('{"data":{"shelves":[{"books":["a"]},{"books":[]}]},"hasNext":true}'))

        when:
        JsonNode merged = GraphQLResponses.mergeIncremental(jsonMapper, accumulated,
            node('{"incremental":[{"items":["x"],"path":["shelves",1,"books",0]},{"items":["b"],"path":["shelves",0,"books",1]}],"hasNext":false}'))

        then:
        map(merged).data.shelves == [[books: ["a", "b"]], [books: ["x"]]]
    }

    @Unroll
    void "an incremental envelope is only a payload of incremental delivery: #json"() {
        expect:
        GraphQLResponses.isResponse(node(json)) == response
        GraphQLResponses.isIncrementalPayload(node(json)) == incremental

        where:
        json                                                                  | response | incremental
        '{"hasNext":false}'                                                   | false    | true
        '{"incremental":[],"hasNext":true}'                                   | false    | true
        '{"data":{"a":1},"hasNext":true}'                                     | true     | true
        '{"hasNext":false,"errors":[]}'                                       | false    | false
        '{"hasNext":false,"data":1}'                                          | false    | false
        '{"data":{"a":1}}'                                                    | true     | true
    }
}
