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
package io.micronaut.graphql.microprofile

import graphql.GraphQL
import graphql.schema.GraphQLSchema
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.core.util.StringUtils
import jakarta.inject.Singleton
import spock.lang.Specification

/**
 * The beans of the module extend the server, so they depend on a GraphQL bean as its own do.
 */
class MicroProfileServerBeansSpec extends Specification {

    private static final Map<String, Object> PROPERTIES = [
        "spec.name"                                    : "MicroProfileServerBeansSpec",
        (DateParseErrorResolver.ENABLED)               : true,
        (LegacyValidationErrorsInstrumentation.ENABLED): true
    ]

    void "the beans of the module exist #condition: #exist"() {
        given:
        ApplicationContext context = ApplicationContext.run(PROPERTIES + properties)

        expect:
        [DateParseErrorResolver, JavaErrorInstrumentation, LegacyValidationErrorsInstrumentation, MicroProfileErrorsConfigurer,
         MicroProfileExceptionResolver, PartialResultsInstrumentation].every { context.containsBean(it) == exist }

        cleanup:
        context.close()

        where:
        condition                      | properties                 || exist
        "with a GraphQL bean"          | [:]                        || true
        "without a GraphQL bean"       | ["graphql.factory": false] || false
        "with graphql.enabled = false" | ["graphql.enabled": false] || false
    }

    @Factory
    @Requires(property = "spec.name", value = "MicroProfileServerBeansSpec")
    static class GraphQLFactory {

        @Singleton
        @Requires(property = "graphql.factory", notEquals = StringUtils.FALSE)
        GraphQL graphQL() {
            GraphQL.newGraphQL(GraphQLSchema.newSchema().build()).build()
        }
    }
}
