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

import graphql.ExecutionResult;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

        assertEquals(1, timer("graphql.request", "graphql.operation.type", "query", "graphql.outcome", "SUCCESS").count());
        assertEquals(1, timer("graphql.request", "graphql.operation.type", "operation", "graphql.outcome", "REQUEST_ERROR").count());
        // an exception whose message is hidden
        assertEquals(1, timer("graphql.request", "graphql.operation.type", "query", "graphql.outcome", "INTERNAL_ERROR").count());
    }

    @Test
    void aCancelledRequestIsTimedAndEndsItsSpan() {
        CompletableFuture<ExecutionResult> result = executor.execute(GraphQLRequest.builder("{ hanging }").build()).toCompletableFuture();

        assertTrue(result.cancel(true));

        assertEquals(1, timer("graphql.request", "graphql.operation.type", "query", "graphql.outcome", "CANCELLED").count());
        SpanData operation = SPANS.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("query")).findFirst().orElseThrow();
        assertEquals("CANCELLED", operation.getAttributes().get(AttributeKey.stringKey("graphql.outcome")));
        // the client went away: not an error of the server
        assertEquals(StatusCode.UNSET, operation.getStatus().getStatusCode());
    }

    @Test
    void aRequestThatAnInterceptorRefusesIsTimedAndEndsItsSpan() {
        ExecutionResult result = executor.execute(GraphQLRequest.builder("{ books { title } }")
                .extensions(Map.of(RefusingInterceptor.REFUSE, true)).build()).toCompletableFuture().join();

        assertFalse(result.isDataPresent());
        assertEquals(1, timer("graphql.request", "graphql.operation.type", "operation", "graphql.outcome", "REJECTED").count());
        SpanData operation = SPANS.getFinishedSpanItems().stream()
                .filter(span -> "REJECTED".equals(span.getAttributes().get(AttributeKey.stringKey("graphql.outcome"))))
                .findFirst().orElseThrow();
        assertEquals(StatusCode.ERROR, operation.getStatus().getStatusCode());
    }

    @Test
    void aRequestThatAnInterceptorRefusesWithAnHttpStatusExceptionIsRejected() {
        CompletableFuture<ExecutionResult> result = executor.execute(GraphQLRequest.builder("{ books { title } }")
                .extensions(Map.of(RefusingInterceptor.REFUSE_WITH_STATUS, true)).build()).toCompletableFuture();

        assertTrue(result.isCompletedExceptionally());
        assertEquals(1, timer("graphql.request", "graphql.operation.type", "operation", "graphql.outcome", "REJECTED").count());
        assertEquals(1, SPANS.getFinishedSpanItems().stream()
                .filter(span -> "REJECTED".equals(span.getAttributes().get(AttributeKey.stringKey("graphql.outcome")))).count());
    }

    @Test
    void anAbortedOperationStillRecordsItsMetricAndFinishesItsSpan() {
        // a valid document, deeper than the default limit of 15
        String query = "{ __schema { types { fields { type " + "{ ofType ".repeat(14) + "{ name }" + " }".repeat(14) + " } } } }";
        assertEquals(query.chars().filter(c -> c == '{').count(), query.chars().filter(c -> c == '}').count());

        ExecutionResult result = executor.execute(GraphQLRequest.builder(query).build()).toCompletableFuture().join();

        assertEquals(1, result.getErrors().size(), result.getErrors()::toString);
        assertTrue(result.getErrors().get(0).getMessage().startsWith("maximum query depth exceeded"), result.getErrors()::toString);
        assertEquals(1, registry.find("graphql.request").timers().stream().mapToLong(Timer::count).sum());
        assertEquals(1, timer("graphql.request", "graphql.operation.type", "query", "graphql.outcome", "REJECTED").count());
        List<SpanData> operations = SPANS.getFinishedSpanItems().stream()
                .filter(span -> span.getAttributes().get(AttributeKey.stringKey("graphql.operation.type")) != null
                        || span.getName().equals("GraphQL Operation"))
                .toList();
        assertEquals(1, operations.size(), operations::toString);
        assertEquals(StatusCode.ERROR, operations.get(0).getStatus().getStatusCode());
    }

    @Test
    void resolverMethodsAreTimedAndTrivialPropertiesAreNot() {
        execute("{ books { id title author { name } } }");
        execute("{ failing }");

        assertEquals(1, timer("graphql.datafetcher", "graphql.field.name", "books", "graphql.field.coordinate", "Query.books",
                "graphql.outcome", "SUCCESS", "graphql.error.type", "NONE").count());
        assertEquals(2, timer("graphql.datafetcher", "graphql.field.name", "author", "graphql.field.coordinate", "Book.author",
                "graphql.outcome", "SUCCESS", "graphql.error.type", "NONE").count());
        assertEquals(1, timer("graphql.datafetcher", "graphql.field.name", "failing", "graphql.field.coordinate", "Query.failing",
                "graphql.outcome", "ERROR", "graphql.error.type", "IllegalStateException").count());
        Set<String> fields = registry.find("graphql.datafetcher").timers().stream()
                .map(timer -> timer.getId().getTag("graphql.field.coordinate")).collect(Collectors.toSet());
        assertEquals(Set.of("Query.books", "Book.author", "Query.failing"), fields);
    }

    @Test
    void dataLoaderBatchesAreTimedAndSized() {
        execute("{ books { author { name } } }");

        Timer batches = registry.find("graphql.dataloader")
                .tags("graphql.loader.name", "Book.author", "graphql.outcome", "SUCCESS", "graphql.error.type", "NONE").timer();
        assertNotNull(batches, () -> "meters: " + registry.getMeters().stream().map(meter -> meter.getId().toString()).toList());
        assertEquals(1, batches.count());
        assertEquals(2.0, registry.find("graphql.dataloader.batch.size").tag("graphql.loader.name", "Book.author").summary().totalAmount());
    }

    @Test
    void theMetersHaveTheTagKeysOfSpringForGraphQL() {
        execute("{ books { author { name } } }");

        assertEquals(Set.of("graphql.operation.type", "graphql.outcome"), tagKeys("graphql.request"));
        // and the schema coordinate, which tells apart the fields of the same name of different types
        assertEquals(Set.of("graphql.field.name", "graphql.field.coordinate", "graphql.outcome", "graphql.error.type"),
                tagKeys("graphql.datafetcher"));
        assertEquals(Set.of("graphql.loader.name", "graphql.outcome", "graphql.error.type"), tagKeys("graphql.dataloader"));
        assertEquals(Set.of("graphql.loader.name"), tagKeys("graphql.dataloader.batch.size"));
    }

    private Set<String> tagKeys(String meter) {
        return registry.find(meter).meters().stream()
                .flatMap(m -> m.getId().getTags().stream())
                .map(io.micrometer.core.instrument.Tag::getKey)
                .collect(Collectors.toSet());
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
        // named after the type alone, which bounds the names of spans
        SpanData operation = spans.get("query");
        assertNotNull(operation, spans::toString);
        assertEquals(SpanKind.INTERNAL, operation.getKind());
        assertEquals("Books", operation.getAttributes().get(AttributeKey.stringKey("graphql.operation.name")));
        assertEquals(parent.getSpanContext().getSpanId(), operation.getParentSpanId());
        assertEquals("query", operation.getAttributes().asMap().entrySet().stream()
                .filter(entry -> entry.getKey().getKey().equals("graphql.operation.type")).findFirst().orElseThrow().getValue());
        assertEquals(operation.getSpanId(), spans.get("Query.books").getParentSpanId());
        assertEquals(operation.getSpanId(), spans.get("Book.author").getParentSpanId());
        assertEquals(operation.getSpanId(), spans.get("dataloader Book.author").getParentSpanId());
        assertNull(spans.get("Book.title"));

        SPANS.reset();
        execute("{ books { title } }");
        SpanData rootOperation = SPANS.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("query")).findFirst().orElseThrow();
        assertEquals(SpanKind.SERVER, rootOperation.getKind());
    }

    @Test
    void aRequestThatAnInterceptorPassesOnAsOneOfItsOwnIsStillObserved() {
        long requests = requests(registry);
        long operations = operationSpans();
        Span parent = openTelemetry.getTracer("test").spanBuilder("http").startSpan();
        try (Scope ignored = parent.makeCurrent()) {
            executor.execute(GraphQLRequest.builder("query Books { books { title author { name } } }")
                    .extensions(Map.of(RefusingInterceptor.REBUILD, true)).build()).toCompletableFuture().join();
        } finally {
            parent.end();
        }
        awaitRequests(registry, requests + 1, operations + 1);

        // timed with the type of its operation, which the instrumentation finds in the context
        assertEquals(1, timer("graphql.request", "graphql.operation.type", "query", "graphql.outcome", "SUCCESS").count());
        Map<String, SpanData> spans = SPANS.getFinishedSpanItems().stream()
                .collect(Collectors.toMap(SpanData::getName, span -> span, (a, b) -> a));
        SpanData operation = spans.get("query");
        assertNotNull(operation, spans::toString);
        assertEquals("SUCCESS", operation.getAttributes().get(AttributeKey.stringKey("graphql.outcome")));
        assertEquals(parent.getSpanContext().getSpanId(), operation.getParentSpanId());
        assertEquals(operation.getSpanId(), spans.get("Query.books").getParentSpanId());
        assertEquals(operation.getSpanId(), spans.get("dataloader Book.author").getParentSpanId());
    }

    @Test
    void aFailingFieldMarksItsSpanAndTheOperation() {
        execute("{ failing }");

        List<SpanData> spans = SPANS.getFinishedSpanItems();
        SpanData field = spans.stream().filter(span -> span.getName().equals("Query.failing")).findFirst().orElseThrow();
        SpanData operation = spans.stream().filter(span -> span.getName().equals("query")).findFirst().orElseThrow();
        assertEquals(StatusCode.ERROR, field.getStatus().getStatusCode());
        assertEquals(StatusCode.ERROR, operation.getStatus().getStatusCode());
        // the type of the exception, without its message, which can hold data of the request
        assertEquals("java.lang.IllegalStateException", field.getAttributes().get(AttributeKey.stringKey("exception.type")));
        assertTrue(field.getEvents().isEmpty(), field.getEvents()::toString);
        assertTrue(field.getAttributes().asMap().values().stream().noneMatch(value -> value.toString().contains("broken")));
    }

    @Test
    void theSpanOfAFieldWhosePublisherFailsAfterTheDataFetcherReturnedRecordsTheFailure() {
        execute("{ late }");

        SpanData field = SPANS.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("Query.late")).findFirst().orElseThrow();
        assertEquals(StatusCode.ERROR, field.getStatus().getStatusCode());
        assertTrue(field.getEndEpochNanos() - field.getStartEpochNanos() >= TimeUnit.MILLISECONDS.toNanos(50));
        assertEquals("java.lang.IllegalStateException", field.getAttributes().get(AttributeKey.stringKey("exception.type")));
        assertTrue(field.getEvents().isEmpty(), field.getEvents()::toString);
        SpanData operation = SPANS.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("query")).findFirst().orElseThrow();
        // the messages of errors are not exported with the operation
        assertEquals("", operation.getStatus().getDescription());
    }

    @Test
    void aFieldResolvedOnAnotherThreadRunsInTheContextOfItsOperation() {
        Map<String, Object> data;
        try (Scope ignored = Baggage.builder().put("region", "eu").build().storeInContext(Context.current()).makeCurrent()) {
            data = executor.execute(GraphQLRequest.builder("{ asyncBooks { region } }").build())
                    .toCompletableFuture().join().getData();
        }

        assertEquals(Map.of("asyncBooks", List.of(Map.of("region", "eu"), Map.of("region", "eu"))), data);
        SpanData books = SPANS.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("Query.asyncBooks")).findFirst().orElseThrow();
        List<SpanData> regions = SPANS.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("Book.region")).toList();
        assertEquals(2, regions.size());
        assertTrue(regions.stream().allMatch(span -> span.getParentSpanId().equals(books.getParentSpanId())));
    }

    private void execute(String query) {
        long requests = requests(registry);
        long spans = operationSpans();
        executor.execute(GraphQLRequest.builder(query).build()).toCompletableFuture().join();
        awaitRequests(registry, requests + 1, spans + 1);
    }

    /**
     * @return the number of requests timed
     */
    static long requests(MeterRegistry registry) {
        return registry.find("graphql.request").timers().stream().mapToLong(Timer::count).sum();
    }

    /**
     * Waits until the observers of the requests, which run once their results complete, maybe
     * after they were joined, have timed them and ended their spans.
     */
    static void awaitRequests(MeterRegistry registry, long requests, long spans) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (requests(registry) < requests || operationSpans() < spans) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Expected " + requests + " requests and " + spans + " spans, timed "
                        + requests(registry) + ", spans " + operationSpans());
            }
            Thread.onSpinWait();
        }
    }

    /**
     * @return the number of the spans of requests that ended
     */
    static long operationSpans() {
        return SPANS.getFinishedSpanItems().stream()
                .filter(span -> span.getAttributes().get(AttributeKey.stringKey("graphql.outcome")) != null).count();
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
