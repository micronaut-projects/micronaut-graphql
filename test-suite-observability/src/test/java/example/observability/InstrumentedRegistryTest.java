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
package example.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.graphql.DataLoaderRegistrar;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.opentelemetry.sdk.trace.data.SpanData;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static example.observability.ObservabilityTest.SPANS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A registry built with the instrumentations, as the guide shows, next to the registrar of a
 * batched resolver, whose data loaders GraphQL adds to a registry of the request.
 */
@MicronautTest
@Property(name = "example.scheduled-registry", value = "true")
class InstrumentedRegistryTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    MeterRegistry registry;

    @Inject
    BeanContext beanContext;

    @Test
    void eachBatchOfTheRegistryIsTimedAndTracedOnceInItsOperation() {
        assertFalse(beanContext.getBeansOfType(DataLoaderRegistrar.class).isEmpty());
        SPANS.reset();
        registry.clear();

        Map<?, ?> response = client.toBlocking().retrieve(HttpRequest.POST("/graphql",
                Map.of("query", "{ books { writer { name } author { name } } }")), Map.class);

        assertNull(response.get("errors"));
        assertEquals(Map.of("books", List.of(
                Map.of("writer", Map.of("name", "Ursula"), "author", Map.of("name", "Ursula")),
                Map.of("writer", Map.of("name", "Iain"), "author", Map.of("name", "Iain")))), response.get("data"));
        Timer authors = registry.find("graphql.dataloader").tag("graphql.loader.name", "authors").timer();
        assertNotNull(authors, () -> registry.getMeters().stream().map(meter -> meter.getId().toString()).toList().toString());
        assertEquals(1, authors.count());
        assertEquals(1, registry.find("graphql.dataloader").tag("graphql.loader.name", "Book.author").timer().count());
        List<SpanData> spans = SPANS.getFinishedSpanItems();
        SpanData operation = spans.stream().filter(span -> span.getName().equals("query")).findFirst().orElseThrow();
        List<SpanData> batches = spans.stream().filter(span -> span.getName().equals("dataloader authors")).toList();
        assertEquals(1, batches.size(), spans::toString);
        // the data loader of the registry gives its batch loader no GraphQL context
        assertEquals(operation.getTraceId(), batches.get(0).getTraceId());
        assertEquals(operation.getSpanId(), batches.get(0).getParentSpanId());
    }
}
