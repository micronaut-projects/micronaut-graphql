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
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.graphql.annotation.GraphQLAccessChecked

class IntrospectedAccessVisitorSpec extends AbstractTypeElementSpec {

    void "the introspection of a type whose access annotations it carries is marked as checked: #description"() {
        when:
        BeanIntrospection<?> introspection = buildBeanIntrospection('test.Account', """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import jakarta.annotation.security.PermitAll;
            import jakarta.annotation.security.RolesAllowed;

            $source
            """)

        then:
        introspection.hasDeclaredAnnotation(GraphQLAccessChecked) == checked

        where:
        description                                       | checked | source
        "no access annotation"                            | true    | '@Introspected class Account { public String getOwner() { return null; } }'
        "one on its getter"                               | true    | '@Introspected class Account { @RolesAllowed("ADMIN") public String getOwner() { return null; } }'
        "one on the type"                                 | true    | '@Introspected @RolesAllowed("ADMIN") class Account { @PermitAll public String getOwner() { return null; } }'
        "a record with one on its component"              | true    | '@Introspected record Account(@RolesAllowed("ADMIN") String owner) {}'
        "one on the getter that an interface declares"    | false   | 'interface Owned { @RolesAllowed("ADMIN") String getOwner(); } @Introspected class Account implements Owned { public String getOwner() { return null; } }'
        "one on the getter of a superclass it overrides"  | false   | 'class Base { @RolesAllowed("ADMIN") public String getOwner() { return null; } } @Introspected class Account extends Base { @Override public String getOwner() { return null; } }'
        "an introspection without annotation metadata"    | false   | '@Introspected(annotationMetadata = false) class Account { public String getOwner() { return null; } }'
    }
}
