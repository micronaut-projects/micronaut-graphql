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
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@MicronautTest
class ObservabilityTest {

    static final InMemorySpanExporter SPANS = InMemorySpanExporter.create();

    @Inject
    GraphQLExecutor executor;

    @Inject
    MeterRegistry registry;

    @Inject
    OpenTelemetry openTelemetry;

    @BeforeEach
    void reset() {
        SPANS.reset();
        registry.clear();
    }

    @Test
    void anOperationIsTimedWithItsTypeAndOutcome() {
        execute("query Books { books { title author { name } } }");
        execute("{ nope }");
        execute("{ failing }");

        assertEquals(1, timer("graphql.request", "operation", "query", "outcome", "SUCCESS").count());
        assertEquals(1, timer("graphql.request", "operation", "unknown", "outcome", "REQUEST_ERROR").count());
        // a failed non-null root field leaves data, which is null
        assertEquals(1, timer("graphql.request", "operation", "query", "outcome", "PARTIAL").count());
    }

    @Test
    void resolverMethodsAreTimedAndTrivialPropertiesAreNot() {
        execute("{ books { id title author { name } } }");
        execute("{ failing }");

        assertEquals(1, timer("graphql.datafetcher", "field", "Query.books", "outcome", "SUCCESS").count());
        assertEquals(2, timer("graphql.datafetcher", "field", "Book.author", "outcome", "SUCCESS").count());
        assertEquals(1, timer("graphql.datafetcher", "field", "Query.failing", "outcome", "ERROR").count());
        Set<String> fields = registry.find("graphql.datafetcher").timers().stream()
                .map(timer -> timer.getId().getTag("field")).collect(Collectors.toSet());
        assertEquals(Set.of("Query.books", "Book.author", "Query.failing"), fields);
    }

    @Test
    void dataLoaderBatchesAreTimedAndSized() {
        execute("{ books { author { name } } }");

        Timer batches = registry.find("graphql.dataloader").tag("outcome", "SUCCESS").timer();
        assertNotNull(batches, () -> "meters: " + registry.getMeters().stream().map(meter -> meter.getId().toString()).toList());
        assertEquals(1, batches.count());
        assertEquals(2.0, registry.find("graphql.dataloader.batch.size").summary().totalAmount());
    }

    @Test
    void anOperationIsAChildSpanOfTheCurrentSpanAndFieldsAreItsChildren() {
        Span parent = openTelemetry.getTracer("test").spanBuilder("http").startSpan();
        try (Scope ignored = parent.makeCurrent()) {
            execute("query Books { books { title author { name } } }");
        } finally {
            parent.end();
        }

        Map<String, SpanData> spans = SPANS.getFinishedSpanItems().stream()
                .collect(Collectors.toMap(SpanData::getName, span -> span, (a, b) -> a));
        SpanData operation = spans.get("query Books");
        assertNotNull(operation, spans::toString);
        assertEquals(parent.getSpanContext().getSpanId(), operation.getParentSpanId());
        assertEquals("query", operation.getAttributes().asMap().entrySet().stream()
                .filter(entry -> entry.getKey().getKey().equals("graphql.operation.type")).findFirst().orElseThrow().getValue());
        assertEquals(operation.getSpanId(), spans.get("Query.books").getParentSpanId());
        assertEquals(operation.getSpanId(), spans.get("Book.author").getParentSpanId());
        assertNull(spans.get("Book.title"));
    }

    @Test
    void aFailingFieldMarksItsSpanAndTheOperation() {
        execute("{ failing }");

        List<SpanData> spans = SPANS.getFinishedSpanItems();
        SpanData field = spans.stream().filter(span -> span.getName().equals("Query.failing")).findFirst().orElseThrow();
        SpanData operation = spans.stream().filter(span -> span.getName().equals("query")).findFirst().orElseThrow();
        assertEquals(StatusCode.ERROR, field.getStatus().getStatusCode());
        assertEquals(StatusCode.ERROR, operation.getStatus().getStatusCode());
        assertTrue(field.getEvents().stream().anyMatch(event -> event.getName().equals("exception")));
    }

    private void execute(String query) {
        executor.execute(GraphQLRequest.builder(query).build()).toCompletableFuture().join();
    }

    private Timer timer(String name, String... tags) {
        Timer timer = registry.find(name).tags(tags).timer();
        assertNotNull(timer, () -> name + " " + List.of(tags) + " in " + registry.getMeters().stream().map(meter -> meter.getId().toString()).toList());
        return timer;
    }

    @Factory
    static class TracingFactory {

        @Bean
        @Singleton
        OpenTelemetry openTelemetry() {
            return OpenTelemetrySdk.builder()
                    .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(SPANS)).build())
                    .build();
        }
    }
}
