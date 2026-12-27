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
package io.micronaut.graphql.docs;

// tag::imports[]
import io.micronaut.context.ApplicationContext;
import io.micronaut.graphql.client.test.GraphQLStubServer;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
// end::imports[]

// tag::clazz[]
class LibraryClientStubTest {

    @Test
    void aBookOfAStubService() {
        try (GraphQLStubServer stub = GraphQLStubServer.start(); // <1>
             ApplicationContext context = ApplicationContext.run(
                     Map.of("micronaut.http.services.library.url", stub.uri().toString()))) { // <2>
            stub.on("BookById").thenData("""
                    {"book": {"id": "1", "title": "Excession", "pages": 451}}
                    """); // <3>

            LibraryClient client = context.getBean(LibraryClient.class);

            assertEquals("Excession", client.bookById("1").title());
            assertEquals(Map.of("id", "1"), stub.requests().get(0).variables()); // <4>
        }
    }
}
// end::clazz[]
