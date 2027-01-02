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

import graphql.GraphQL
import graphql.schema.GraphQLSchema
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.core.util.StringUtils
import io.micronaut.graphql.micrometer.GraphQLMetricsConfiguration
import io.micronaut.graphql.persisted.PersistedDocumentsConfiguration
import io.micronaut.graphql.tracing.GraphQLTracingConfiguration
import io.micronaut.graphql.ws.GraphQLWsConfiguration
import io.micronaut.serde.ObjectMapper
import io.opentelemetry.api.OpenTelemetry
import jakarta.inject.Singleton
import spock.lang.Specification

/**
 * The beans of the module depend on a {@link GraphQL} bean one by one, or by their own package: a
 * condition of the package {@code io.micronaut.graphql} would also apply to its subpackages in the
 * other modules, such as those of the client, which work without one.
 */
class GraphQLServerBeansSpec extends Specification {

    private static final Map<String, Object> EVERY_FEATURE = [
        "spec.name"                                  : "GraphQLServerBeansSpec",
        "graphql.graphiql.enabled"                   : true,
        "graphql.graphql-ws.enabled"                 : true,
        "graphql.schema.printer.enabled"             : true,
        "graphql.persisted-documents.enabled"        : true,
        "graphql.http.sse.keep-alive"                : "1s",
        "graphql.http.batching.enabled"              : true,
        "graphql.http.multipart.enabled"             : true,
        "graphql.execution.document-cache.enabled"   : true,
        "graphql.execution.limits.max-depth"         : 10,
        "graphql.execution.errors.default-message"   : "Failed",
        "graphql.execution.introspection.enabled"    : true,
        "graphql.execution.incremental.enabled"      : true
    ]

    /**
     * The codecs of the public types, which serve nothing by themselves. Those that Micronaut
     * Serialization generates cannot have a condition, so the one written by hand, which reads a
     * response as the generated one does not, has none either. That of input values belongs to the
     * annotations, which a client uses too.
     */
    private static final List<String> CODECS = [
        "GraphQLResponseBodyDeserializer",
        "InputValueSerializer",
        "SerdeGraphQLRequestBodyDeserializer",
        "SerdeGraphQLRequestBodySerializer",
        "SerdeGraphQLResponseBodyDeserializer"
    ].collect { "io.micronaut.graphql.\$" + it + "\$Definition" as String }

    void "no bean of the server exists #condition"() {
        given:
        ApplicationContext context = ApplicationContext.run(EVERY_FEATURE + properties)

        expect:
        moduleBeans(context) - CODECS == []

        and: "a response body can still be read"
        context.getBean(ObjectMapper).readValue('{"data":{"a":1}}', GraphQLResponseBody).specification == [data: [a: 1]]

        cleanup:
        context.close()

        where:
        condition                      | properties
        "without a GraphQL bean"       | ["graphql.factory": false]
        "with graphql.enabled = false" | ["graphql.enabled": false]
    }

    void "the beans of the server exist with a GraphQL bean"() {
        given:
        ApplicationContext context = ApplicationContext.run(EVERY_FEATURE)
        List<String> beans = moduleBeans(context)

        expect:
        [GraphQLController, GraphiQLController, GraphQLConfiguration, GraphQLHttpConfiguration, GraphQLExecutionConfiguration,
         GraphQLExecutor, GraphQLWsConfiguration, GraphQLMetricsConfiguration, GraphQLTracingConfiguration,
         PersistedDocumentsConfiguration].every { context.containsBean(it) }
        (beans - CODECS).size() > 30

        cleanup:
        context.close()
    }

    private static List<String> moduleBeans(ApplicationContext context) {
        URL module = GraphQLExecutor.protectionDomain.codeSource.location
        return context.allBeanDefinitions
            .findAll { it.class.protectionDomain.codeSource.location == module }
            .collect { it.class.name }
            .sort()
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLServerBeansSpec")
    static class Beans {

        @Singleton
        @Requires(property = "graphql.factory", notEquals = StringUtils.FALSE)
        GraphQL graphQL() {
            GraphQL.newGraphQL(GraphQLSchema.newSchema().build()).build()
        }

        @Singleton
        MeterRegistry meterRegistry() {
            new SimpleMeterRegistry()
        }

        @Singleton
        OpenTelemetry openTelemetry() {
            OpenTelemetry.noop()
        }
    }
}
