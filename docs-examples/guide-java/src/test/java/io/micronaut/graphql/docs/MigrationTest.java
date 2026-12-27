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

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.exceptions.BeanInstantiationException;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the page on moving from Micronaut GraphQL Tools says about the traps.
 */
class MigrationTest {

    @Test
    void aDirectiveThatReadsWhatTheFetcherReturnsReadsAFuture() {
        Map<String, Object> data = data(Map.of(), "{ shout shoutBeforeMoving }");

        assertEquals("HELLO", data.get("shout"));
        assertTrue(data.get("shoutBeforeMoving").toString().startsWith("JAVA.UTIL.CONCURRENT.COMPLETABLEFUTURE@"));
    }

    @Test
    void anAsynchronousMethodRunsOnTheEventLoopUnlessItSaysWhere() {
        Map<String, Object> data = data(Map.of(), "{ resolverThread blockingResolverThread }");

        assertTrue(onEventLoop(data.get("resolverThread")), data.toString());
        assertFalse(onEventLoop(data.get("blockingResolverThread")), data.toString());
    }

    @Test
    void withATimeoutTheOperationStartsOffTheEventLoop() {
        Map<String, Object> data = data(Map.of("graphql.execution.timeout", "10s"), "{ resolverThread }");

        assertFalse(onEventLoop(data.get("resolverThread")), data.toString());
    }

    @Test
    void aSchemaThatCannotBeBuiltFailsEveryRequest() {
        HttpClientResponseException e = assertThrows(HttpClientResponseException.class,
                () -> data(Map.of("spec.unregistered-scalar", true), "{ shout }"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, e.getStatus());
    }

    @Test
    void withTheCheckItStopsTheStart() {
        Map<String, Object> properties = Map.of("spec.unregistered-scalar", true, "spec.name", "SchemaCheckTest");

        assertThrows(BeanInstantiationException.class, () -> ApplicationContext.run(properties).close());
    }

    private static boolean onEventLoop(Object thread) {
        return thread.toString().toLowerCase(Locale.ROOT).contains("eventloop");
    }

    private static Map<String, Object> data(Map<String, Object> properties, String query) {
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, properties);
             HttpClient client = server.getApplicationContext().createBean(HttpClient.class, server.getURL())) {
            Map<String, Object> response = client.toBlocking().retrieve(
                    HttpRequest.POST("/graphql", Map.of("query", query)), Argument.mapOf(String.class, Object.class));
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) response.get("data");
            return data;
        }
    }
}
