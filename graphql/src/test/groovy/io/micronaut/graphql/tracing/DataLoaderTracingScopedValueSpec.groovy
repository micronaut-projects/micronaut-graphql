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
package io.micronaut.graphql.tracing

import graphql.GraphQLContext
import groovy.transform.CompileStatic
import io.micronaut.core.propagation.PropagatedContextConfiguration
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.context.Context
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import org.dataloader.BatchLoaderContextProvider
import org.dataloader.BatchLoaderEnvironment
import org.dataloader.BatchLoaderWithContext
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderOptions
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

/**
 * Runs in the task of its own that propagates the context with scoped values.
 */
class DataLoaderTracingScopedValueSpec extends Specification {

    void "a traced batch is dispatched with scoped-value propagation, as a child of the operation"() {
        given:
        PropagatedContextConfiguration.set(PropagatedContextConfiguration.Mode.SCOPED_VALUE)
        InMemorySpanExporter spans = InMemorySpanExporter.create()
        OpenTelemetry openTelemetry = openTelemetry(spans)
        GraphQLDataLoaderTracing tracing = new GraphQLDataLoaderTracing(openTelemetry, new GraphQLTracingConfiguration())
        Span operation = openTelemetry.getTracer("test").spanBuilder("query").startSpan()
        GraphQLContext context = GraphQLContext.newContext()
                .of(GraphQLTracingInstrumentation.TRACE_CONTEXT_KEY, Context.root().with(operation))
                .build()
        DataLoader<String, String> loader = DataLoaderFactory.newDataLoader("Book.author",
                { List<String> keys, BatchLoaderEnvironment environment ->
                    CompletableFuture.completedFuture(keys.collect { it.toUpperCase() })
                } as BatchLoaderWithContext<String, String>,
                DataLoaderOptions.newOptions()
                        .setInstrumentation(tracing)
                        .setBatchLoaderContextProvider({ context } as BatchLoaderContextProvider)
                        .build())

        when:
        CompletableFuture<String> first = loader.load("a")
        CompletableFuture<String> second = loader.load("b")
        loader.dispatch()
        List<String> values = [first.join(), second.join()]
        operation.end()

        then:
        PropagatedContextConfiguration.get() == PropagatedContextConfiguration.Mode.SCOPED_VALUE
        values == ["A", "B"]
        SpanData batch = spans.finishedSpanItems.find { it.name == "dataloader Book.author" }
        batch != null
        batch.parentSpanId == operation.spanContext.spanId
        batch.attributes.get(io.opentelemetry.api.common.AttributeKey.longKey("graphql.dataloader.batch.size")) == 2L

        cleanup:
        PropagatedContextConfiguration.reset()
    }

    @CompileStatic
    private static OpenTelemetry openTelemetry(InMemorySpanExporter spans) {
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build()
        return OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build()
    }
}
