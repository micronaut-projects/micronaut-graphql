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

import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification

@MicronautTest
class AccountApiTest extends Specification {

    @Inject
    @Client("/")
    HttpClient client

    void "anyone may query hello"() {
        expect:
        query(null, "{ hello }").contains('"hello":"world"')
    }

    void "only an administrator may query accounts"() {
        expect:
        query(null, "{ accounts }").contains("UNAUTHORIZED")
        query("alice", "{ accounts }").contains("FORBIDDEN")
        query("root", "{ accounts }").contains('"accounts":42')
    }

    private String query(String user, String document) {
        def request = HttpRequest.POST("/graphql", [query: document])
        if (user != null) {
            request.basicAuth(user, "secret")
        }
        client.toBlocking().retrieve(request)
    }
}
