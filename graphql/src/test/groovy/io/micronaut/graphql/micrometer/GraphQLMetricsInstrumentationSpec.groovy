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
package io.micronaut.graphql.micrometer

import graphql.GraphqlErrorBuilder
import graphql.Scalars
import graphql.execution.DataFetcherResult
import graphql.execution.ExecutionStepInfo
import graphql.execution.ResultPath
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.GraphQLFieldDefinition
import graphql.schema.GraphQLObjectType
import io.micrometer.core.instrument.MockClock
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.GraphQLRequestOutcome
import io.micrometer.core.instrument.simple.SimpleConfig
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import spock.lang.Specification

import java.time.Duration
import java.util.concurrent.TimeUnit

class GraphQLMetricsInstrumentationSpec extends Specification {

    MockClock clock = new MockClock()
    SimpleMeterRegistry registry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock)
    GraphQLMetricsInstrumentation instrumentation = new GraphQLMetricsInstrumentation(registry)

    void "uses MeterRegistry clock and records DataFetcherResult errors as ERROR"() {
        given:
        def field = GraphQLFieldDefinition.newFieldDefinition().name("title").type(Scalars.GraphQLString).build()
        def type = GraphQLObjectType.newObject().name("Book").field(field).build()
        def env = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
                .parentType(type)
                .fieldDefinition(field)
                .executionStepInfo(ExecutionStepInfo.newExecutionStepInfo().type(Scalars.GraphQLString).path(ResultPath.parse("/title")).build())
                .build()
        def params = new InstrumentationFieldFetchParameters(null, { env }, null, false)

        when:
        def fieldCtx = instrumentation.beginFieldFetching(params, null)
        clock.add(Duration.ofMillis(25))
        fieldCtx.onCompleted(DataFetcherResult.newResult().data("ok")
                .error(GraphqlErrorBuilder.newError().message("partial error").build()).build(), null)

        then:
        def dfTimer = registry.find(GraphQLMetrics.DATA_FETCHER).tag(GraphQLMetrics.OUTCOME_TAG, GraphQLMetrics.ERROR).timer()
        dfTimer != null
        dfTimer.id.tags*.key as Set == ["graphql.field.name", "graphql.field.coordinate", "graphql.outcome", "graphql.error.type"] as Set
        dfTimer.id.getTag("graphql.field.name") == "title"
        dfTimer.id.getTag("graphql.field.coordinate") == "Book.title"
        dfTimer.id.getTag("graphql.error.type") == "DataFetchingException"
        dfTimer.totalTime(TimeUnit.MILLISECONDS) == 25d
    }

    void "a DataFetcherResult error whose classification is named NONE is recorded as ERROR"() {
        given:
        def field = GraphQLFieldDefinition.newFieldDefinition().name("title").type(Scalars.GraphQLString).build()
        def type = GraphQLObjectType.newObject().name("Book").field(field).build()
        def env = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
                .parentType(type)
                .fieldDefinition(field)
                .executionStepInfo(ExecutionStepInfo.newExecutionStepInfo().type(Scalars.GraphQLString).path(ResultPath.parse("/title")).build())
                .build()
        def params = new InstrumentationFieldFetchParameters(null, { env }, null, false)

        when:
        instrumentation.beginFieldFetching(params, null).onCompleted(DataFetcherResult.newResult().data("ok")
                .error(GraphqlErrorBuilder.newError().message("partial error").errorType(ApplicationErrors.NONE).build()).build(), null)

        then:
        registry.find(GraphQLMetrics.DATA_FETCHER).tag(GraphQLMetrics.OUTCOME_TAG, GraphQLMetrics.SUCCESS).timer() == null
        registry.find(GraphQLMetrics.DATA_FETCHER).tag(GraphQLMetrics.OUTCOME_TAG, GraphQLMetrics.ERROR).timer().id.getTag("graphql.error.type") == "NONE"
    }

    enum ApplicationErrors implements graphql.ErrorClassification {
        NONE
    }

    void "the observation of a request records its timer once it completes, with its outcome"() {
        given:
        def observation = instrumentation.observe(GraphQLRequest.builder("{ title }").build())

        when:
        clock.add(Duration.ofMillis(35))
        observation.complete(GraphQLRequestOutcome.TIMEOUT, null, null)

        then:
        def timer = registry.find(GraphQLMetrics.REQUEST)
                .tag("graphql.operation.type", "operation")
                .tag("graphql.outcome", "TIMEOUT").timer()
        timer.count() == 1L
        timer.totalTime(TimeUnit.MILLISECONDS) == 35d
    }
}
