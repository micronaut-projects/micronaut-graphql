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

import graphql.Scalars
import graphql.execution.ExecutionStepInfo
import graphql.execution.ResultPath
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLObjectType
import groovy.transform.CompileStatic
import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.trace.Span
import io.opentelemetry.sdk.OpenTelemetrySdk
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import spock.lang.Specification

class GraphQLTracingInstrumentationSpec extends Specification {

    InMemorySpanExporter spans = InMemorySpanExporter.create()

    GraphQLTracingInstrumentation instrumentation = new GraphQLTracingInstrumentation(openTelemetry(spans), new GraphQLTracingConfiguration())

    void "overlapping fetches of a field at the same path each run with their own span"() {
        given: "two events of a subscription, which fetch the same field at the same path"
        def state = instrumentation.createState(null)
        instrumentation.beginExecution(null, state)
        def first = parameters()
        def second = parameters()
        def current = { Span.current().spanContext.spanId } as DataFetcher<String>

        when: "the second fetch begins before the first one's data fetcher runs"
        def firstContext = instrumentation.beginFieldFetching(first, state)
        def secondContext = instrumentation.beginFieldFetching(second, state)
        def firstFetcher = instrumentation.instrumentDataFetcher(current, first, state)
        def secondFetcher = instrumentation.instrumentDataFetcher(current, second, state)
        String secondSpan = secondFetcher.get(second.environment)
        String firstSpan = firstFetcher.get(first.environment)
        firstContext.onCompleted("value", null)

        then: "each fetcher ran with its own span, which ends when its fetch completes"
        firstSpan != secondSpan
        spans.finishedSpanItems*.spanId == [firstSpan]

        when:
        secondContext.onCompleted("value", null)

        then:
        spans.finishedSpanItems*.spanId == [firstSpan, secondSpan]
    }

    @CompileStatic
    private static OpenTelemetry openTelemetry(InMemorySpanExporter spans) {
        SdkTracerProvider tracerProvider = SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build()
        return OpenTelemetrySdk.builder().setTracerProvider(tracerProvider).build()
    }

    private static InstrumentationFieldFetchParameters parameters() {
        def field = GraphQLFieldDefinition.newFieldDefinition().name("ticks").type(Scalars.GraphQLInt).build()
        def type = GraphQLObjectType.newObject().name("Subscription").field(field).build()
        def environment = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
                .parentType(type)
                .fieldDefinition(field)
                .executionStepInfo(ExecutionStepInfo.newExecutionStepInfo().type(Scalars.GraphQLInt).path(ResultPath.parse("/ticks")).build())
                .build()
        return new InstrumentationFieldFetchParameters(null, { environment }, null, false)
    }
}
