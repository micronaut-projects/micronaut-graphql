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
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.graphql.annotation.GraphQLAccessChecked
import jakarta.annotation.security.RolesAllowed

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy

class GroovyIntrospectedAccessVisitorSpec extends AbstractBeanDefinitionSpec {

    void "the introspection of a Groovy type whose access annotations it carries is marked as checked: #description"() {
        when:
        BeanIntrospection<?> introspection = buildBeanIntrospection('test.Account', """
            package test

            import io.micronaut.core.annotation.Introspected
            import jakarta.annotation.security.RolesAllowed

            @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
            @RolesAllowed("ADMIN")
            @interface AdminOnly {
            }

            $source
            """)

        then:
        introspection.hasDeclaredAnnotation(GraphQLAccessChecked) == checked

        where:
        description                                                    | checked | source
        "one on its getter"                                            | true    | '@Introspected class Account { @RolesAllowed("ADMIN") String getOwner() { null } }'
        "one on the getter that an interface declares"                 | false   | 'interface Owned { @RolesAllowed("ADMIN") String getOwner() }; @Introspected class Account implements Owned { String getOwner() { null } }'
        "one on a property"                                            | true    | '@Introspected class Account { @AdminOnly String owner }'
        "one on the setter of a property, whose getter Groovy adds"     | false   | '@Introspected class Account { String owner = "a"; @RolesAllowed("ADMIN") void setOwner(String owner) { } }'
        "one on a property and another on its setter"                  | false   | '@Introspected class Account { @AdminOnly String owner = "a"; @RolesAllowed("USER") void setOwner(String owner) { } }'
        "one on a lazy property, whose field has another name"         | false   | '@Introspected class Account { @AdminOnly @Lazy String owner = "a" }'
        "one on the property of a trait, whose field Groovy adds"      | false   | 'trait Owned { @AdminOnly String owner = "a" }; @Introspected class Account implements Owned { }'
        "one on the property of a trait of a library"                  | false   | '@Introspected class Account implements io.micronaut.graphql.processor.LibraryOwned { }'
        "a superclass of Kotlin, whose annotations Groovy may not see" | false   | '@Introspected class Account extends kotlin.random.Random { int nextBits(int count) { 0 }; String getOwner() { null } }'
    }
}

@Retention(RetentionPolicy.RUNTIME)
@RolesAllowed("ADMIN")
@interface LibraryAdminOnly {
}

trait LibraryOwned {
    @LibraryAdminOnly
    String owner = "a"
}
