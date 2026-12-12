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
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.json.JsonMapper
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "graphql.execution.incremental.enabled", value = "true")
class DeferTest {

    @Inject
    lateinit var tester: GraphQLTester

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var jsonMapper: JsonMapper

    @Test
    fun deferredAuthor() {
        // tag::defer[]
        val responses = tester
            .document("""{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }""")
            .executeIncremental() // <1>
            .take(2)
        responses[0].path("book.title").entity(String::class.java).isEqualTo("Excession") // <2>
        val payload = responses[1].toMap() // <3>
        // end::defer[]
        assertEquals(mapOf(
            "incremental" to listOf(mapOf(
                "path" to listOf("book"),
                "label" to "author",
                "data" to mapOf("author" to mapOf("name" to "Iain M. Banks")))),
            "hasNext" to false), payload)
    }

    @Test
    fun multipartResponse() {
        val response = client.toBlocking().exchange(HttpRequest.POST("/graphql", mapOf("query" to QUERY))
            .header(HttpHeaders.ACCEPT, "multipart/mixed;deferSpec=20220824, application/json"), ByteArray::class.java)
        val body = String(response.body()!!, Charsets.UTF_8)
        assertEquals("multipart/mixed; boundary=\"-\"; deferSpec=20220824", response.header(HttpHeaders.CONTENT_TYPE))
        // the framing: a delimiter line before each part, and the close delimiter line after the last
        assertTrue(body.startsWith(DELIMITER), body)
        assertTrue(body.endsWith(CLOSE_DELIMITER), body)
        val parts = body.substring(DELIMITER.length, body.length - CLOSE_DELIMITER.length).split(DELIMITER)
        assertEquals(2, parts.size, body)
        parts.forEach { assertTrue(it.startsWith(PART_HEADERS), it) }
        // the JSON of each part, as objects
        assertEquals(mapOf(
            "data" to mapOf("book" to mapOf("title" to "Excession")),
            "hasNext" to true), json(parts[0]))
        assertEquals(mapOf(
            "incremental" to listOf(mapOf(
                "path" to listOf("book"),
                "label" to "author",
                "data" to mapOf("author" to mapOf("name" to "Iain M. Banks")))),
            "hasNext" to false), json(parts[1]))
    }

    private fun json(part: String): Map<*, *> =
        jsonMapper.readValue(part.substring(PART_HEADERS.length), Map::class.java)!!

    @Test
    fun refusedWithoutMultipart() {
        val e = assertThrows(HttpClientResponseException::class.java) {
            client.toBlocking().exchange(HttpRequest.POST("/graphql", mapOf("query" to QUERY))
                .header(HttpHeaders.ACCEPT, "application/json"), String::class.java)
        }
        assertEquals(406, e.code())
    }

    companion object {
        const val QUERY = """{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }"""
        const val DELIMITER = "\r\n---\r\n"
        const val CLOSE_DELIMITER = "\r\n-----\r\n"
        const val PART_HEADERS = "Content-Type: application/json; charset=utf-8\r\n\r\n"
    }
}
