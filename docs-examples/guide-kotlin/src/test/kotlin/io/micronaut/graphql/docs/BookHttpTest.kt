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
import org.junit.jupiter.api.Assertions.assertEquals

// tag::imports[]
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.graphql.test.HttpGraphQLTransport
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.json.JsonMapper
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Test
// end::imports[]

@Property(name = "spec.name", value = "BookHttpTest")
// tag::clazz[]
@MicronautTest
class BookHttpTest {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var jsonMapper: JsonMapper

    @Test
    fun books() {
        val tester = GraphQLTester.create(HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)
        tester.document("{ books { title } }").executeAndVerify()
    }
    // end::clazz[]

    // tag::headers[]
    @Test
    fun booksWithHeaders() {
        val tester = GraphQLTester.create(HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)
        tester.document("{ books { title } }")
            .header("X-Request-Id", "123")
            .headers(mapOf("Accept-Language" to "en"))
            .executeAndVerify()
    }
    // end::headers[]

    @Inject
    lateinit var recorder: HeaderRecorder

    @Test
    fun theHeadersReachTheServer() {
        booksWithHeaders()
        assertEquals(mapOf("X-Request-Id" to "123", "Accept-Language" to "en"), recorder.headers)
    }
// tag::clazz[]
}
// end::clazz[]
