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
package example.microprofile;

import io.micronaut.graphql.test.GraphQLTester;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class MicroProfileRuntimeTest {

    @Inject
    GraphQLTester tester;

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void aCheckedExceptionShowsItsMessageAndAnUncheckedOneTheDefaultMessage() {
        tester.document("{ villain(name: \"Loki\") { name } }").execute()
            .errors().expect(error -> "Loki is not a hero".equals(error.message()));
        tester.document("{ sidekick(name: \"Robin\") { name } }").execute()
            .errors().expect(error -> "Something went wrong".equals(error.message()));
    }

    @Test
    void thePartialResultsOfAGraphQLExceptionAreReturnedWithItsError() {
        GraphQLTester.Response response = tester.document("{ heroNames }").execute();

        response.errors().expect(error -> "Failed to find one or more heroes".equals(error.message()));
        response.path("heroNames").entityList(String.class).containsExactly("Iron Man", null, "Hulk");
    }

    @Test
    void theSchemaIsServedWhereMicroProfileGraphQLServesIt() {
        String schema = client.toBlocking().retrieve("/graphql/schema.graphql");

        assertTrue(schema.contains("type Superhero {"), schema);
    }

    @Test
    void aRequestThatFailsHasStatus200ForAClientThatAcceptsJson() {
        HttpResponse<Map> response = client.toBlocking().exchange(HttpRequest.POST("/graphql", Map.of("query", "{ allHeroes {"))
            .accept(MediaType.APPLICATION_JSON_TYPE), Map.class);

        assertEquals(200, response.code());
        assertTrue(response.body().containsKey("errors"));
    }
}
