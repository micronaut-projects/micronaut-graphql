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
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Prototype
import io.micronaut.inject.BeanDefinition
import io.micronaut.runtime.http.scope.RequestScope
import jakarta.inject.Singleton

import java.nio.file.Path

class MicroProfileScopesSpec extends CompilingSpec {

    void "the CDI scope #scope of a @GraphQLApi class maps onto the Micronaut scope #expected"() {
        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.Api', """
            package test;

            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            @jakarta.enterprise.context.$scope
            public class Api {
                @Query
                public String hello() { return "Hi"; }
            }
            """)

        then:
        definition.getScopeName().get() == expected.name
        !definition.hasAnnotation("jakarta.enterprise.context." + scope)

        where:
        scope               | expected
        "ApplicationScoped" | Singleton
        "RequestScoped"     | RequestScope
        "Dependent"         | Singleton
    }

    void "a @Dependent @GraphQLApi class is one instance, as MicroProfile GraphQL treats it as if it were a singleton, so its state lasts between calls"() {
        given:
        Path api = compile("test.Api", '''
            package test;

            import org.eclipse.microprofile.graphql.*;

            @GraphQLApi
            @jakarta.enterprise.context.Dependent
            public class Api {
                private int calls;

                @Query
                public int calls() { return ++calls; }
            }
            ''')
        ApplicationContext context = start([:], api)
        GraphQL graphQL = context.getBean(GraphQL)

        expect:
        graphQL.execute('{ calls }').data == [calls: 1]
        graphQL.execute('{ calls }').data == [calls: 2]
        graphQL.execute('{ first: calls second: calls }').data == [first: 3, second: 4]

        cleanup:
        context?.close()
    }

    void "the CDI scope #scope maps onto a Micronaut scope on any bean, such as a dependency of a @GraphQLApi class"() {
        when:
        BeanDefinition<?> definition = buildBeanDefinition('test.HeroDatabase', """
            package test;

            @jakarta.enterprise.context.$scope
            public class HeroDatabase {
            }
            """)

        then:
        definition.isSingleton() == singleton
        definition.hasDeclaredAnnotation(Prototype) == prototype
        !definition.getScopeName().filter { it.startsWith("jakarta.enterprise") }.isPresent()

        where:
        scope               | singleton | prototype
        "ApplicationScoped" | true      | false
        "Dependent"         | false     | true
    }
}
