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
import io.micronaut.context.annotation.Property;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@MicronautTest
@Property(name = "graphql.execution.timeout", value = "100ms")
class ObservabilityTimeoutTest {

    @Inject
    GraphQLExecutor executor;

    @Inject
    MeterRegistry registry;

    @BeforeEach
    void reset() {
        ObservabilityTest.SPANS.reset();
        registry.clear();
    }

    @Test
    void anOperationThatTimesOutWhileAResolverHangsIsTimedAndEndsItsSpan() {
        ExecutionResult result = executor.execute(GraphQLRequest.builder("{ hanging }").build()).toCompletableFuture().join();

        assertEquals("TIMEOUT", result.getErrors().get(0).getErrorType().toString());
        ObservabilityTest.awaitRequests(registry, 1, 1);
        assertEquals(1, ObservabilityTest.requests(registry));
        assertNotNull(registry.find("graphql.request").tags("graphql.operation.type", "query", "graphql.outcome", "TIMEOUT").timer());
        SpanData operation = ObservabilityTest.SPANS.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals("query")).findFirst().orElseThrow();
        assertEquals("TIMEOUT", operation.getAttributes().get(AttributeKey.stringKey("graphql.outcome")));
        assertEquals(StatusCode.ERROR, operation.getStatus().getStatusCode());
    }
}
