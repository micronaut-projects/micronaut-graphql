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
package io.micronaut.graphql.pagination

import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.data.model.CursoredPage
import io.micronaut.data.model.CursoredPageable
import io.micronaut.data.model.Page
import io.micronaut.data.model.Pageable
import io.micronaut.data.model.Sort
import io.micronaut.graphql.annotation.GraphQLAccessChecked
import spock.lang.Specification

class DataConnectionsSpec extends Specification {

    void "a page starts right after any cursor, whatever its size"() {
        when: "a client fetched two items, then asks for three after the second"
        Pageable pageable = DataConnections.pageable(3, DataConnections.offsetCursor(1))

        then:
        pageable.offset == 2
        pageable.size == 3
        pageable.limit.offset() == 2
        pageable.limit.maxResults() == 3

        when: "it resumes after an edge inside a page"
        Pageable interior = DataConnections.pageable(2, DataConnections.offsetCursor(4))

        then:
        interior.offset == 5
        interior.next().offset == 7
        interior.previous().offset == 3
    }

    void "no access annotation of #type.simpleName is looked for by reflection, which a native image does not allow"() {
        expect:
        BeanIntrospection.getIntrospection(type).hasDeclaredAnnotation(GraphQLAccessChecked)

        where:
        type << [Connection, Edge, PageInfo]
    }

    void "a connection built from a page has the cursors of the page's offsets"() {
        given:
        Pageable pageable = DataConnections.pageable(2, DataConnections.offsetCursor(2))

        when:
        Connection<String> connection = DataConnections.of(Page.of(['d', 'e'], pageable, 10L))

        then:
        connection.edges*.cursor.collect { DataConnections.offset(it) } == [3L, 4L]
        connection.pageInfo.hasNextPage
        connection.pageInfo.hasPreviousPage
    }

    void "a connection built from a page that has every item has no other page, whether its total is known: #total"() {
        when:
        Connection<String> connection = DataConnections.of(Page.of(['a', 'b'], Pageable.unpaged(), total))

        then:
        connection.edges*.cursor.collect { DataConnections.offset(it) } == [0L, 1L]
        !connection.pageInfo.hasNextPage
        !connection.pageInfo.hasPreviousPage

        when:
        CursoredPage<String> page = CursoredPage.of(['a', 'b'], pageable, [Pageable.Cursor.of('a'), Pageable.Cursor.of('b')], total)
        Connection<String> cursored = DataConnections.of(page, cursor -> cursor.get(0).toString())

        then:
        cursored.edges*.cursor == ['a', 'b']
        !cursored.pageInfo.hasNextPage
        !cursored.pageInfo.hasPreviousPage

        where:
        total | pageable
        2L    | Pageable.unpaged()
        null  | Pageable.unpaged()
        2L    | CursoredPageable.from(Sort.unsorted())
    }

    void "a cursor of the last representable offset is rejected"() {
        when:
        DataConnections.pageable(2, DataConnections.offsetCursor(Long.MAX_VALUE))

        then:
        def e = thrown(IllegalArgumentException)
        e.message.startsWith("No item can follow the cursor")

        expect: "the page number of a large offset does not overflow"
        DataConnections.pageable(1, DataConnections.offsetCursor(Long.MAX_VALUE - 1)).number == Integer.MAX_VALUE
    }

    void "#description is rejected"() {
        when:
        DataConnections.pageable(first, after)

        then:
        thrown(IllegalArgumentException)

        where:
        description         | first | after
        "a size of zero"    | 0     | null
        "a size above max"  | 1001  | null
        "a foreign cursor"  | 2     | Base64.urlEncoder.encodeToString("other:1".bytes)
        "a negative cursor" | 2     | DataConnections.offsetCursor(-1)
        "an oversized cursor"| 2    | "a" * 65
    }

    void "pageable supports custom max size and rejects non-positive max size"() {
        when:
        def pageable = DataConnections.pageable(2000, null, 2500)

        then:
        pageable.size == 2000

        when:
        DataConnections.pageable(10, null, 0)

        then:
        thrown(IllegalArgumentException)

        when:
        DataConnections.pageable(51, null, 50)

        then:
        thrown(IllegalArgumentException)
    }

    void "empty page at positive offset reports no previous page and offsetPageable validates arguments"() {
        when:
        def connection = DataConnections.of(Page.of([], Pageable.from(2, 5), 0L))

        then:
        !connection.pageInfo.hasPreviousPage

        when:
        new OffsetPageable(-1, 5, io.micronaut.data.model.Sort.UNSORTED, false)

        then:
        thrown(IllegalArgumentException)

        when:
        new OffsetPageable(0, 0, io.micronaut.data.model.Sort.UNSORTED, false)

        then:
        thrown(IllegalArgumentException)
    }
}
