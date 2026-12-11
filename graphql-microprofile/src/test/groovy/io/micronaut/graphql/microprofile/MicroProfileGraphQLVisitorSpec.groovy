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

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.graphql.annotation.Argument
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.inject.BeanDefinition

class MicroProfileGraphQLVisitorSpec extends AbstractTypeElementSpec {

    void "the annotations of MicroProfile GraphQL are mapped onto those of Micronaut GraphQL"() {
        when:
        BeanDefinition<?> definition = build('''
            @Query
            public String getGreeting(@DefaultValue("Hi") String greeting) { return greeting; }

            @Query("named")
            public String other() { return ""; }

            public int length(@Source Book book) { return 0; }

            public java.util.List<String> titles(@Source java.util.List<Book> books) { return null; }
            ''')

        then:
        definition.hasStereotype(GraphQLApi)
        method(definition, "getGreeting").stringValue(Query).get() == "greeting"
        method(definition, "getGreeting").arguments[0].annotationMetadata.stringValue(Argument, "defaultValue").get() == '"Hi"'
        method(definition, "other").stringValue(Query).get() == "named"
        method(definition, "length").stringValue(Field).get() == "length"
        !method(definition, "length").hasAnnotation(Batched)
        method(definition, "titles").hasAnnotation(Batched)
    }

    void "#description fails the build"() {
        when:
        build(resolvers)

        then:
        def e = thrown(RuntimeException)
        e.message.contains(message)

        where:
        description                  | resolvers                                                                          | message
        "@DateFormat"                | '@Query public String date(@DateFormat("yyyy") java.time.LocalDate date) { return ""; }' | "@DateFormat of MicroProfile GraphQL is not supported by Micronaut GraphQL"
        "@NumberFormat"              | '@Query @NumberFormat("#.0") public double number() { return 0; }'                   | "@NumberFormat of MicroProfile GraphQL is not supported by Micronaut GraphQL"
        "a JSON default value"       | '@Query public String books(@DefaultValue("{}") Book book) { return ""; }'           | "@DefaultValue of MicroProfile GraphQL is supported for strings, numbers, booleans and enums"
        "a default value on a method" | '@Query @DefaultValue("1") public String one() { return ""; }'                     | "@DefaultValue of MicroProfile GraphQL is supported on the arguments of a method only"
    }

    private static io.micronaut.inject.ExecutableMethod<?, ?> method(BeanDefinition<?> definition, String name) {
        return definition.executableMethods.find { it.methodName == name }
    }

    private BeanDefinition<?> build(String resolvers) {
        buildBeanDefinition('test.Api', '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @io.micronaut.core.annotation.Introspected
            class Book {
                private String title;
                public String getTitle() { return title; }
                public void setTitle(String title) { this.title = title; }
            }

            @GraphQLApi
            public class Api {
            ''' + resolvers + '''
            }
            ''')
    }
}
