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

// tag::imports[]
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.graphql.test.HttpGraphQLTransport
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.json.JsonMapper
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import spock.lang.Specification
// end::imports[]

@Property(name = "spec.name", value = "BookHttpTest")
// tag::clazz[]
@MicronautTest
class BookHttpTest extends Specification {

    @Inject
    @Client("/")
    HttpClient client

    @Inject
    JsonMapper jsonMapper

    void "the books are listed over HTTP"() {
        given:
        def tester = GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)

        expect:
        tester.document("{ books { title } }").executeAndVerify()
    }
    // end::clazz[]

    // tag::headers[]
    void "transport headers are sent over HTTP"() {
        given:
        def tester = GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)

        expect:
        tester.document("{ books { title } }")
            .header("X-Request-Id", "123")
            .headers([("Accept-Language"): "en"])
            .executeAndVerify()
    }
    // end::headers[]

    @Inject
    HeaderRecorder recorder

    void "the transport headers reach the server"() {
        when:
        GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)
            .document("{ books { title } }")
            .header("X-Request-Id", "123")
            .headers([("Accept-Language"): "en"])
            .executeAndVerify()

        then:
        recorder.headers() == ["X-Request-Id": "123", "Accept-Language": "en"]
    }
// tag::clazz[]
}
// end::clazz[]
