/*
 * Copyright 2017-2019 original authors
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
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.env.Environment
import io.micronaut.context.exceptions.BeanInstantiationException
import io.micronaut.core.util.StringUtils
import io.micronaut.http.annotation.Controller
import jakarta.inject.Singleton
import spock.lang.Specification

import java.time.Duration

/**
 * @author Marcel Overdijk
 * @author James Kleeh
 * @since 1.0
 */
class GraphQLConfigurationSpec extends Specification {

    void "the controller can only be built from the execution configuration and the blocking executor"() {
        expect: "no constructor builds a default configuration, which would ignore the configured one"
        GraphQLController.constructors*.parameterTypes == [[GraphQLExecutor, GraphQLJsonSerializer, GraphQLHttpConfiguration,
                                                            GraphQLExecutionConfiguration, java.util.concurrent.ExecutorService] as Class[]]
    }

    void "the application does not start with a value of #key that is no #type"() {
        when: "Micronaut would give a setting that may be null none, which turns the limit off"
        ApplicationContext.run(["spec.name": GraphQLConfigurationSpec.simpleName, (key): value], Environment.TEST)

        then:
        def e = thrown(BeanInstantiationException)
        e.message.contains("$key: \"$value\" is no $type")

        where:
        key                                          | value     | type
        "graphql.execution.timeout"                  | 5         | "Duration"
        "graphql.execution.limits.max-depth"         | "abc"     | "Integer"
        "graphql.execution.limits.max-complexity"    | "1,000"   | "Integer"
        "graphql.execution.limits.max-tokens"        | "15k"     | "Integer"
        "graphql.execution.limits.max-document-length" | "100kb" | "Integer"
        "graphql.execution.limits.max-errors"        | "ten"     | "Integer"
        "graphql.http.execution-rejected-status"     | "4xx"     | "Integer"
        "graphql.http.sse.keep-alive"                | 15        | "Duration"
        "graphql.graphql-ws.keep-alive"              | "15"      | "Duration"
        "graphql.graphql-ws.idle-timeout"            | "never"   | "Duration"
        // numbers, as YAML gives them, which Micronaut makes an Integer of whatever they are
        "graphql.execution.limits.max-errors"        | 2147483648L | "Integer"
        "graphql.execution.limits.max-depth"         | 4294967311L | "Integer"
        "graphql.execution.limits.max-complexity"    | 0.5       | "Integer"
        "graphql.execution.limits.max-tokens"        | 1.0e300d  | "Integer"
        "graphql.execution.limits.max-document-length" | Double.POSITIVE_INFINITY | "Integer"
        "graphql.execution.limits.max-document-length" | 0.5f    | "Integer"
        "graphql.execution.limits.max-errors"        | "2147483648" | "Integer"
        "graphql.execution.limits.max-depth"         | "0.5"     | "Integer"
    }

    void "the application starts with settings that are valid, or empty, which turns a limit off"() {
        when:
        ApplicationContext context = ApplicationContext.run(["spec.name"                                : GraphQLConfigurationSpec.simpleName,
                                                             "graphql.execution.timeout"                : "5s",
                                                             "graphql.execution.limits.max-depth"       : "7",
                                                             "graphql.execution.limits.maxComplexity"   : 9,
                                                             "graphql.execution.limits.max-tokens"      : 11L,
                                                             "graphql.execution.limits.max-document-length": 1.3e2d,
                                                             "graphql.execution.limits.max-errors"      : ""], Environment.TEST)
        def configuration = context.getBean(GraphQLExecutionConfiguration)

        then:
        configuration.timeout == Duration.ofSeconds(5)
        configuration.limits.maxDepth == 7
        configuration.limits.maxComplexity == 9
        configuration.limits.maxTokens == 11
        configuration.limits.maxDocumentLength == 130
        configuration.limits.maxErrors == null

        cleanup:
        context?.close()
    }

    void "a limit may be a #value.class.simpleName that is an integer"() {
        when:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLConfigurationSpec.simpleName,
                                                             "graphql.execution.limits.max-document-length": value], Environment.TEST)

        then:
        context.getBean(GraphQLExecutionConfiguration).limits.maxDocumentLength == 134217728

        cleanup:
        context?.close()

        where: "the text of the Float is 1.3421773E8"
        value << [134217728f, 134217728d, 134217728L, 134217728G, 134217728.0G]
    }

    void "test no graphql bean provided"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLConfigurationSpec.simpleName,
                                                             "graphql.factory": false], Environment.TEST)

        expect:
        !context.containsBean(GraphQLExecutor)
        !context.containsBean(GraphQLController)

        cleanup:
        context.close()
    }

    void "test graphql bean provided"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLConfigurationSpec.simpleName], Environment.TEST)

        expect:
        context.containsBean(GraphQLExecutor)
        context.containsBean(GraphQLController)
        context.getBeanDefinition(GraphQLController).getAnnotation(Controller).getRequiredValue(String) == "/graphql"

        cleanup:
        context.close()
    }

    void "test custom graphql path"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLConfigurationSpec.simpleName,
                                                             "graphql.path": "/custom-graphql"], Environment.TEST)

        expect:
        context.containsBean(GraphQLExecutor)
        context.containsBean(GraphQLController)
        context.getBeanDefinition(GraphQLController).getAnnotation(Controller).getRequiredValue(String) == "/custom-graphql"
        context.getBean(GraphQLConfiguration).path == "/custom-graphql"

        cleanup:
        context.close()
    }

    void "test graphql disabled"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": GraphQLConfigurationSpec.simpleName,
                                                             "graphql.enabled": false], Environment.TEST)

        expect:
        !context.containsBean(GraphQLExecutor)
        !context.containsBean(GraphQLController)

        cleanup:
        context.close()
    }

    @Factory
    static class GraphQLFactory {

        @Bean
        @Singleton
        @Requires(property = "graphql.factory", notEquals = StringUtils.FALSE)
        @Requires(property = "spec.name", value = "GraphQLConfigurationSpec")
        GraphQL graphQL() {
            def schema = GraphQLSchema.newSchema().build()
            GraphQL.newGraphQL(schema).build()
        }
    }
}
