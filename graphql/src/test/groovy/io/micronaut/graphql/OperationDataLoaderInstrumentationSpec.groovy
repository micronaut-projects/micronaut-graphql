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
package io.micronaut.graphql

import groovy.transform.CompileStatic
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.graphql.micrometer.GraphQLDataLoaderMetrics
import io.micronaut.graphql.micrometer.GraphQLMetrics
import io.micronaut.graphql.tracing.GraphQLDataLoaderTracing
import io.micronaut.graphql.tracing.GraphQLTracingConfiguration
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import org.dataloader.BatchLoaderEnvironment
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderOptions
import org.dataloader.DataLoaderRegistry
import org.dataloader.instrumentation.ChainedDataLoaderInstrumentation
import org.dataloader.instrumentation.DataLoaderInstrumentation
import org.dataloader.instrumentation.DataLoaderInstrumentationContext
import org.dataloader.instrumentation.DataLoaderInstrumentationHelper
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

class OperationDataLoaderInstrumentationSpec extends Specification {

    List<String> calls = []

    void "the instrumentations that began end, the last first, when another fails to begin"() {
        given:
        def chain = new OperationDataLoaderInstrumentation([recording("a"), recording("b"), failingToBegin()])

        when:
        chain.beginBatchLoader(Stub(DataLoader), [], BatchLoaderEnvironment.newBatchLoaderEnvironment().build())

        then:
        IllegalStateException failure = thrown()
        calls == ["begin a", "begin b", "dispatched b", "completed b " + failure.message, "dispatched a", "completed a " + failure.message]
    }

    void "a batch whose instrumentation fails to begin ends with one error span and one error timer"() {
        given:
        InMemorySpanExporter spans = InMemorySpanExporter.create()
        OpenTelemetry openTelemetry = openTelemetry(spans)
        SimpleMeterRegistry meters = new SimpleMeterRegistry()
        def chain = new OperationDataLoaderInstrumentation([
                new GraphQLDataLoaderTracing(openTelemetry, new GraphQLTracingConfiguration()),
                new GraphQLDataLoaderMetrics(meters),
                failingToBegin()])
        def loader = Stub(DataLoader) { getName() >> "authors" }

        when:
        chain.beginBatchLoader(loader, ["k1"], BatchLoaderEnvironment.newBatchLoaderEnvironment().build())

        then:
        thrown(IllegalStateException)
        spans.finishedSpanItems.size() == 1
        spans.finishedSpanItems[0].name == "dataloader authors"
        spans.finishedSpanItems[0].status.statusCode == StatusCode.ERROR
        meters.find(GraphQLMetrics.DATA_LOADER).timers()*.id*.getTag(GraphQLMetrics.OUTCOME_TAG) == [GraphQLMetrics.ERROR]
        meters.find(GraphQLMetrics.DATA_LOADER).timers()*.count() == [1L]
        !PropagatedContext.find().isPresent()
    }

    void "every instrumentation ends, the last first, when another fails to end"() {
        given:
        def chain = new OperationDataLoaderInstrumentation([recording("a"), failingToEnd(), recording("b")])
        def context = chain.beginBatchLoader(Stub(DataLoader), [], BatchLoaderEnvironment.newBatchLoaderEnvironment().build())

        when:
        context.onDispatched()

        then:
        thrown(IllegalStateException)
        calls == ["begin a", "begin b", "dispatched b", "dispatched a"]

        when:
        calls.clear()
        context.onCompleted([], null)

        then:
        thrown(IllegalStateException)
        calls == ["completed b", "completed a"]
    }

    void "a data loader built with the instrumentations of the request calls each once: #description"() {
        given:
        def a = recording("a")
        def b = recording("b")
        def other = recording("other")
        def chain = new OperationDataLoaderInstrumentation([a, b])
        def registry = new OperationDataLoaderRegistry(chain)
        DataLoader<String, String> loader = DataLoaderFactory.newDataLoader({ List<String> keys -> CompletableFuture.completedFuture(keys) } as org.dataloader.BatchLoader,
                DataLoaderOptions.newOptions().setInstrumentation(own(a, b, other)).build())

        when:
        DataLoader<String, String> registered = register(registry, loader)
        def value = registered.load("k")
        registry.dispatchAll()

        then:
        value.getNow(null) == "k"
        calls.findAll { it.startsWith("begin") } == expected

        where:
        [description, own, expected, register] << [
            [
                ["a chain of them", { x, y, z -> new ChainedDataLoaderInstrumentation([x, y]) }, ["begin a", "begin b"]],
                ["one of them", { x, y, z -> y }, ["begin a", "begin b"]],
                ["them and one of its own", { x, y, z -> new ChainedDataLoaderInstrumentation([x, z, y]) }, ["begin a", "begin b", "begin other"]],
                ["one of its own", { x, y, z -> z }, ["begin a", "begin b", "begin other"]],
                ["none", { x, y, z -> DataLoaderInstrumentationHelper.NOOP_INSTRUMENTATION }, ["begin a", "begin b"]]
            ],
            [
                { into, added -> into.registerAndGet("loader", added) },
                { into, added -> into.computeIfAbsent("loader", { name -> added }) },
                { into, added -> into.register("loader", added).getDataLoader("loader") },
                { into, added -> into.register(added.transform { it.name("loader") }).getDataLoader("loader") }
            ]
        ].combinations { row, how -> [*row, how] }
    }

    @CompileStatic
    private static OpenTelemetry openTelemetry(InMemorySpanExporter spans) {
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build()
        return OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build()
    }

    private DataLoaderInstrumentation recording(String name) {
        return new DataLoaderInstrumentation() {
            @Override
            DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> dataLoader, List<?> keys, BatchLoaderEnvironment environment) {
                calls << "begin " + name
                return new DataLoaderInstrumentationContext<List<?>>() {
                    @Override
                    void onDispatched() {
                        calls << "dispatched " + name
                    }

                    @Override
                    void onCompleted(List<?> result, Throwable t) {
                        calls << "completed " + name + (t == null ? "" : " " + t.message)
                    }
                }
            }
        }
    }

    private static DataLoaderInstrumentation failingToBegin() {
        return new DataLoaderInstrumentation() {
            @Override
            DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> dataLoader, List<?> keys, BatchLoaderEnvironment environment) {
                throw new IllegalStateException("begin")
            }
        }
    }

    private static DataLoaderInstrumentation failingToEnd() {
        return new DataLoaderInstrumentation() {
            @Override
            DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> dataLoader, List<?> keys, BatchLoaderEnvironment environment) {
                return new DataLoaderInstrumentationContext<List<?>>() {
                    @Override
                    void onDispatched() {
                        throw new IllegalStateException("dispatched")
                    }

                    @Override
                    void onCompleted(List<?> result, Throwable t) {
                        throw new IllegalStateException("completed")
                    }
                }
            }
        }
    }
}
