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

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.graphql.annotation.GraphQLError
import io.micronaut.graphql.GraphQLErrorMethods
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.ExecutableMethod

class GraphQLErrorVisitorSpec extends AbstractTypeElementSpec {

    static final String INVALID = "The @GraphQLError method test.Errors.handle is invalid: "

    void "a @GraphQLError method that #description compiles, and the runtime accepts it"() {
        when:
        BeanDefinition<?> definition = build(method)
        ExecutableMethod<?, ?> handle = definition.executableMethods.find { it.methodName == "handle" }
        // the processor of the runtime, which is not public
        def methods = new GraphQLErrorMethods(null)
        methods.process(definition, handle)

        then:
        handle.hasAnnotation(GraphQLError)
        methods.handlers().size() == 1

        where:
        description                                          | method
        "returns an error"                                   | 'graphql.GraphQLError handle(IllegalStateException e) { return null; }'
        "returns a list of errors"                           | 'java.util.List<graphql.GraphQLError> handle(IllegalStateException e) { return null; }'
        "returns a raw list"                                 | '@SuppressWarnings("rawtypes") java.util.List handle(IllegalStateException e) { return null; }'
        "returns a list of Object"                           | 'java.util.List<Object> handle(IllegalStateException e) { return null; }'
        "returns a list of any type"                         | 'java.util.List<?> handle(IllegalStateException e) { return null; }'
        "returns a list of a subtype of the error"           | 'java.util.List<? extends graphql.GraphQLError> handle(IllegalStateException e) { return null; }'
        "returns a set of errors"                            | 'java.util.Set<graphql.GraphQLError> handle(IllegalStateException e) { return null; }'
        "returns a subtype of the error"                     | 'graphql.GraphqlErrorException handle(IllegalStateException e) { return null; }'
        "takes the environment"                              | 'graphql.GraphQLError handle(IllegalStateException e, graphql.schema.DataFetchingEnvironment env) { return null; }'
        "takes the error"                                    | 'graphql.GraphQLError handle(IllegalStateException e, graphql.GraphQLError error) { return null; }'
        "takes the environment, then the error"              | 'graphql.GraphQLError handle(IllegalStateException e, graphql.schema.DataFetchingEnvironment env, graphql.GraphQLError error) { return null; }'
        "takes the error, then the environment"              | 'graphql.GraphQLError handle(IllegalStateException e, graphql.GraphQLError error, graphql.schema.DataFetchingEnvironment env) { return null; }'
        "takes a Throwable"                                  | 'graphql.GraphQLError handle(Throwable e) { return null; }'
        "takes an exception of a type variable"              | '<E extends RuntimeException> graphql.GraphQLError handle(E e) { return null; }'
        "is static"                                          | 'static graphql.GraphQLError handle(IllegalStateException e) { return null; }'
    }

    void "a @GraphQLError method that #description fails the build"() {
        when:
        build(method)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(INVALID + message)

        where:
        description                                          | method                                                                                             | message
        "takes no parameter"                                 | 'graphql.GraphQLError handle() { return null; }'                                                   | "its first parameter must be the exception it handles"
        "takes no exception first"                           | 'graphql.GraphQLError handle(String e) { return null; }'                                           | "its first parameter must be the exception it handles"
        "takes the exception second"                         | 'graphql.GraphQLError handle(graphql.GraphQLError error, IllegalStateException e) { return null; }' | "its first parameter must be the exception it handles"
        "takes an array of exceptions"                       | 'graphql.GraphQLError handle(Throwable[] e) { return null; }'                                      | "its first parameter must be the exception it handles"
        "returns nothing"                                    | 'void handle(IllegalStateException e) { }'                                                         | "it must return a graphql.GraphQLError or a list of them"
        "returns a String"                                   | 'String handle(IllegalStateException e) { return null; }'                                          | "it must return a graphql.GraphQLError or a list of them"
        "returns a Map"                                      | 'java.util.Map<String, graphql.GraphQLError> handle(IllegalStateException e) { return null; }'      | "it must return a graphql.GraphQLError or a list of them"
        "returns an array of errors"                         | 'graphql.GraphQLError[] handle(IllegalStateException e) { return null; }'                          | "it must return a graphql.GraphQLError or a list of them"
        "returns a list of String"                           | 'java.util.List<String> handle(IllegalStateException e) { return null; }'                          | "it must return a graphql.GraphQLError or a list of them, not a collection of java.lang.String"
        "returns a list of a subtype of String"              | 'java.util.List<? extends CharSequence> handle(IllegalStateException e) { return null; }'          | "it must return a graphql.GraphQLError or a list of them, not a collection of java.lang.CharSequence"
        "takes a String after the exception"                 | 'graphql.GraphQLError handle(IllegalStateException e, String other) { return null; }'               | "a parameter after the exception can only be the DataFetchingEnvironment or the graphql.GraphQLError"
        "takes a subtype of the error after the exception"   | 'graphql.GraphQLError handle(IllegalStateException e, graphql.GraphqlErrorException other) { return null; }' | "a parameter after the exception can only be the DataFetchingEnvironment or the graphql.GraphQLError"
        "takes an array of errors after the exception"       | 'graphql.GraphQLError handle(IllegalStateException e, graphql.GraphQLError[] other) { return null; }' | "a parameter after the exception can only be the DataFetchingEnvironment or the graphql.GraphQLError"
    }

    void "an invalid parameter is reported where it is declared"() {
        when:
        build('''graphql.GraphQLError handle(
                    IllegalStateException e,
                    String other) { return null; }''')

        then: "on the line of the parameter, not that of the method"
        def e = thrown(RuntimeException)
        e.message.contains("Errors.java:9: error: " + INVALID + "a parameter after the exception")
    }

    void "each invalid part of a method is reported"() {
        when:
        build('String handle(String e, Integer other) { return null; }')

        then:
        def e = thrown(RuntimeException)
        e.message.contains(INVALID + "its first parameter must be the exception it handles")
        e.message.contains(INVALID + "it must return a graphql.GraphQLError or a list of them")
        e.message.contains(INVALID + "a parameter after the exception can only be the DataFetchingEnvironment or the graphql.GraphQLError")
    }

    void "a @GraphQLError method of a class that is no bean is checked, as a bean may extend it"() {
        when:
        buildBeanDefinition('test.Errors', '''
            package test;

            abstract class Errors {
                @io.micronaut.graphql.annotation.GraphQLError
                String handle(IllegalStateException e) { return null; }
            }
            ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains(INVALID + "it must return a graphql.GraphQLError or a list of them")
    }

    private BeanDefinition<?> build(String method) {
        buildBeanDefinition('test.Errors', """
            package test;

            @jakarta.inject.Singleton
            class Errors {
                @io.micronaut.graphql.annotation.GraphQLError
                ${method}
            }
            """)
    }
}
