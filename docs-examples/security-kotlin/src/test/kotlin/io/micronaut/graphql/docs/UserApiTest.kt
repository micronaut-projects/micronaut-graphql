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

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@MicronautTest
class UserApiTest {

    @Inject
    @field:Client("/")
    lateinit var client: HttpClient

    @Inject
    lateinit var tester: GraphQLTester

    @Test
    fun aResolverTakesTheUserOfTheRequest() {
        val root = query("root", "{ account { owner balance } }")
        assertTrue(root.contains("\"owner\":\"root\"") && root.contains("\"balance\":100"), root)
        assertTrue(query(null, "{ account { owner } }").contains("UNAUTHORIZED"))
        assertTrue(query(null, "{ greeting }").contains("\"greeting\":\"Hello\""))
        assertTrue(query("alice", "{ greeting }").contains("\"greeting\":\"Hello alice\""))
    }

    @Test
    fun onlyAnAdministratorMayReadTheBalanceOfAnAccount() {
        val alice = query("alice", "{ account { owner balance } }")
        assertTrue(alice.contains("\"owner\":\"alice\"") && alice.contains("\"balance\":null") && alice.contains("FORBIDDEN"), alice)
    }

    @Test
    fun aFieldThatTakesTheUserNeedsOne() {
        assertTrue(query("alice", "{ me }").contains("\"me\":\"alice\""))
        assertTrue(query(null, "{ me }").contains("UNAUTHORIZED"))
    }

    @Test
    fun theTesterRunsRequestsAsAUser() {
        // tag::users[]
        tester.document("{ accounts }") // <1>
            .execute()
            .errors()
            .expect { error -> error.classification() == "UNAUTHORIZED" }

        tester.withUser("root", "ADMIN") // <2>
            .document("{ accounts }")
            .execute()
            .path("accounts").entity(Int::class.java).isEqualTo(42)

        tester.withUser(Authentication.build("alice", listOf("USER"))) // <3>
            .document("{ whoami }")
            .execute()
            .path("whoami").entity(String::class.java).isEqualTo("alice")
        // end::users[]
    }

    private fun query(user: String?, document: String): String {
        val request = HttpRequest.POST("/graphql", mapOf("query" to document))
        if (user != null) {
            request.basicAuth(user, "secret")
        }
        return client.toBlocking().retrieve(request)
    }
}
