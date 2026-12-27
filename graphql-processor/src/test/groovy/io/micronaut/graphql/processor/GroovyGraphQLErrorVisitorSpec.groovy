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
package io.micronaut.graphql.processor

import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec
import io.micronaut.inject.BeanDefinition

class GroovyGraphQLErrorVisitorSpec extends AbstractBeanDefinitionSpec {

    static final String INVALID = "The @GraphQLError method test.GroovyErrors.handle is invalid: "

    void "Groovy @GraphQLError methods that #description compile"() {
        when:
        BeanDefinition<?> definition = build(method)

        then:
        definition.executableMethods.find { it.methodName == "handle" } != null

        where:
        description                              | method
        "return an error"                        | 'GraphQLError handle(IllegalStateException e) { null }'
        "return a list of errors"                | 'List<GraphQLError> handle(IllegalStateException e) { [] }'
        "return a raw list"                      | 'List handle(IllegalStateException e) { [] }'
        "take the environment, then the error"   | 'GraphQLError handle(IllegalStateException e, DataFetchingEnvironment env, GraphQLError error) { null }'
        "take the error, then the environment"   | 'GraphQLError handle(IllegalStateException e, GraphQLError error, DataFetchingEnvironment env) { null }'
    }

    void "a Groovy @GraphQLError method that #description fails the compilation"() {
        when:
        build(method)

        then:
        def e = thrown(Throwable)
        e.message.contains(INVALID + message)

        where:
        description                              | method                                                         | message
        "takes no parameter"                     | 'GraphQLError handle() { null }'                               | "its first parameter must be the exception it handles"
        "takes no exception first"               | 'GraphQLError handle(String e) { null }'                       | "its first parameter must be the exception it handles"
        "returns a String"                       | 'String handle(IllegalStateException e) { null }'              | "it must return a graphql.GraphQLError or a list of them"
        "returns a list of String"               | 'List<String> handle(IllegalStateException e) { [] }'          | "it must return a graphql.GraphQLError or a list of them, not a collection of java.lang.String"
        "takes a String after the exception"     | 'GraphQLError handle(IllegalStateException e, String other) { null }' | "a parameter after the exception can only be the DataFetchingEnvironment or the graphql.GraphQLError"
    }

    private BeanDefinition<?> build(String method) {
        buildBeanDefinition('test.GroovyErrors', """
            package test

            import graphql.GraphQLError
            import graphql.schema.DataFetchingEnvironment

            @jakarta.inject.Singleton
            class GroovyErrors {
                @io.micronaut.graphql.annotation.GraphQLError
                ${method}
            }
            """)
    }
}
