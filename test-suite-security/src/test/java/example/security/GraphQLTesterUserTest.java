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
package example.security;

import io.micronaut.graphql.test.GraphQLTester;
import io.micronaut.graphql.test.HttpGraphQLTransport;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.json.JsonMapper;
import io.micronaut.security.authentication.Authentication;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs requests as a user with the tester, in process and over HTTP.
 */
@MicronautTest
class GraphQLTesterUserTest {

    @Inject
    GraphQLTester tester;

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    JsonMapper jsonMapper;

    @Test
    void anAnonymousRequestIsDeniedAFieldThatNeedsARole() {
        tester.document("{ accounts }")
            .execute()
            .errors()
            .expect(error -> "UNAUTHORIZED".equals(error.classification()))
            .path("accounts").valueIsNull();
    }

    @Test
    void aUserWithoutTheRoleIsForbidden() {
        tester.withUser("alice", "USER")
            .document("{ accounts }")
            .execute()
            .errors()
            .expect(error -> "FORBIDDEN".equals(error.classification()))
            .path("accounts").valueIsNull();
    }

    @Test
    void aUserWithTheRoleGetsTheField() {
        tester.withUser("root", "ADMIN")
            .document("{ accounts audit }")
            .execute()
            .path("accounts").entity(Integer.class).isEqualTo(42);
    }

    @Test
    void theUserIsBoundToAnAuthenticationParameterAndIsThePrincipalOfTheRequest() {
        GraphQLTester.Response response = tester.withUser(Authentication.build("alice", List.of("USER")))
            .document("{ whoami me maybe principal }")
            .execute();

        response.path("whoami").entity(String.class).isEqualTo("alice");
        response.path("me").entity(String.class).isEqualTo("alice");
        response.path("maybe").entity(String.class).isEqualTo("alice");
        response.path("principal").entity(String.class).isEqualTo("alice");
    }

    @Test
    void overHttpTheCredentialsOfTheUserAreSentInstead() {
        GraphQLTester overHttp = GraphQLTester.create(new HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper);
        String credentials = Base64.getEncoder().encodeToString("root:secret".getBytes(StandardCharsets.UTF_8));

        overHttp.document("{ accounts whoami }")
            .header("Authorization", "Basic " + credentials)
            .execute()
            .path("accounts").entity(Integer.class).isEqualTo(42);

        IllegalStateException e = assertThrows(IllegalStateException.class,
            () -> overHttp.withUser("root", "ADMIN").document("{ accounts }").execute());
        assertTrue(e.getMessage().contains("cannot run a request as a user"), e.getMessage());
    }
}
