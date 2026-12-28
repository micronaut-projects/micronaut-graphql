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

import graphql.ExecutionResult
import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import groovy.transform.CompileStatic
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux
import reactor.core.publisher.Sinks
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

class SubscriptionTracingSpec extends Specification {

    InMemorySpanExporter spans = InMemorySpanExporter.create()

    @AutoCleanup
    ApplicationContext context = ApplicationContext.builder(["spec.name": SubscriptionTracingSpec.simpleName])
            .singletons(openTelemetry(spans))
            .start()

    void "the span of a field of an event ends once its resolver has the value, or fails"() {
        given:
        Ticks ticks = context.getBean(Ticks)
        List<ExecutionResult> events = []
        def subscription = subscribe(events)

        when: "the resolver of a field of the first event runs"
        def value = new CompletableFuture<String>()
        ticks.emit { value }

        then: "its span is open, after that of the request, which ended as it gave the stream"
        spans.finishedSpanItems*.name.contains("subscription")
        valueSpans().empty

        when:
        value.complete("one")

        then:
        events*.getData() == [[tick: [value: "one"]]]
        valueSpans()*.status*.statusCode == [StatusCode.UNSET]

        when: "that of the second event fails"
        def failure = new CompletableFuture<String>()
        ticks.emit { failure }
        assert valueSpans().size() == 1
        failure.completeExceptionally(new IllegalStateException())

        then:
        events.size() == 2
        valueSpans()*.status*.statusCode == [StatusCode.UNSET, StatusCode.ERROR]

        cleanup:
        subscription?.dispose()
    }

    void "the span of a field of an event, whose resolver blocks its thread, ends as the client goes away"() {
        given:
        Ticks ticks = context.getBean(Ticks)
        def subscription = subscribe([])
        def running = new CountDownLatch(1)
        def end = new CountDownLatch(1)

        when:
        def thread = Thread.start {
            ticks.emit {
                running.countDown()
                end.await(10, TimeUnit.SECONDS)
                "late"
            }
        }
        assert running.await(5, TimeUnit.SECONDS)

        then:
        valueSpans().empty

        when:
        subscription.dispose()

        then:
        valueSpans().size() == 1

        when: "the resolver returns after all"
        end.countDown()
        thread.join(5000)

        then:
        valueSpans().size() == 1
    }

    private List<SpanData> valueSpans() {
        return spans.finishedSpanItems.findAll { it.name == "Tick.value" }
    }

    private subscribe(List<ExecutionResult> events) {
        ExecutionResult result = context.getBean(GraphQLExecutor)
                .execute(GraphQLRequest.builder("subscription { tick { value } }").build())
                .toCompletableFuture().get(5, TimeUnit.SECONDS)
        return Flux.from(result.getData() as Publisher<ExecutionResult>).subscribe { events << it }
    }

    @CompileStatic
    private static OpenTelemetry openTelemetry(InMemorySpanExporter spans) {
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build()
        return OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build()
    }

    @Singleton
    @Requires(property = "spec.name", value = "SubscriptionTracingSpec")
    static class Ticks {

        final Sinks.Many<Supplier<Object>> sink = Sinks.many().unicast().onBackpressureBuffer()

        /**
         * Gives an event, whose field gets the value of the supplier.
         */
        void emit(Supplier<Object> value) {
            sink.tryEmitNext(value).orThrow()
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "SubscriptionTracingSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL(Ticks ticks) {
            def registry = new SchemaParser().parse("""
                type Query { hello: String }
                type Subscription { tick: Tick }
                type Tick { value: String }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("tick", { ticks.sink.asFlux() } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Tick")
                            .dataFetcher("value", { it.<Supplier<Object>> getSource().get() } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
