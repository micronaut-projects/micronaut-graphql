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
import io.micronaut.context.annotation.Prototype
import io.micronaut.inject.BeanDefinition
import io.micronaut.runtime.http.scope.RequestScope
import jakarta.inject.Singleton

class MicroProfileScopesSpec extends AbstractTypeElementSpec {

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
        "Dependent"         | Prototype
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
