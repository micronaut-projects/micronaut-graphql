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

            import io.micronaut.core.annotation.Creator;
            import io.micronaut.core.annotation.Introspected;
            import jakarta.annotation.security.PermitAll;
            import jakarta.annotation.security.RolesAllowed;
            import io.micronaut.security.annotation.Secured;

            @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
            @RolesAllowed("ADMIN")
            @interface AdminOnly {
            }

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
        "one on a superclass"                             | false   | '@RolesAllowed("ADMIN") class Base { } @Introspected class Account extends Base { public String getOwner() { return null; } }'
        "one on an interface"                             | false   | '@RolesAllowed("ADMIN") interface Owned { } @Introspected class Account implements Owned { public String getOwner() { return null; } }'
        "one on an interface of its interface"            | false   | '@RolesAllowed("ADMIN") interface Owned { } interface Named extends Owned { } @Introspected class Account implements Named { public String getOwner() { return null; } }'
        "one that it inherits from a superclass"          | true    | '@Secured("ADMIN") class Base { } @Introspected class Account extends Base { public String getOwner() { return null; } }'
        "one that it inherits from an interface"          | true    | '@Secured("ADMIN") interface Owned { } @Introspected class Account implements Owned { public String getOwner() { return null; } }'
        "one that its getter inherits"                    | true    | 'interface Owned { @Secured("ADMIN") String getOwner(); } @Introspected class Account implements Owned { public String getOwner() { return null; } }'
        "one on a parameter of its constructor"           | false   | '@Introspected class Account { Account(@AdminOnly String owner) { } public String getOwner() { return null; } }'
        "one on that of a constructor beside a creator"   | false   | '@Introspected class Account { Account(@AdminOnly String owner) { } @Creator static Account of(String name) { return new Account(name); } public String getOwner() { return null; } }'
        "one on that of a second constructor"             | false   | '@Introspected class Account { @Creator Account() { } Account(@AdminOnly String owner) { } public String getOwner() { return null; } }'
        "one on a parameter of another name, which may be a placeholder" | false | '@Introspected class Account { Account(@AdminOnly String name) { } public String getOwner() { return null; } }'
        "one on a parameter beside a property that carries it" | true | '@Introspected class Account { Account(@AdminOnly String owner) { } @RolesAllowed("ADMIN") public String getOwner() { return null; } }'
        "one on the getter of an interface whose name has its second letter in upper case" | false | 'interface Mailed { @RolesAllowed("ADMIN") String geteMail(); } @Introspected class Account implements Mailed { public String geteMail() { return null; } }'
        "one on a getter that takes the environment"      | false   | '@Introspected class Account { public String getOwner() { return null; } @RolesAllowed("ADMIN") public String getOwner(graphql.schema.DataFetchingEnvironment environment) { return null; } }'
        "one on the getter of an interface that has another prefix" | false | 'interface Owned { @RolesAllowed("ADMIN") String readOwner(); } @Introspected @io.micronaut.core.annotation.AccessorsStyle(readPrefixes = "read") class Account implements Owned { public String readOwner() { return null; } }'
        "one on a getter that takes another argument"     | true    | '@Introspected class Account { public String getOwner() { return null; } @RolesAllowed("ADMIN") public String getOwner(String key) { return null; } }'
        "one on the field isOwner of the getter isOwner"  | false   | '@Introspected class Account { @AdminOnly private boolean isOwner; public boolean isOwner() { return isOwner; } }'
        "a superclass of Kotlin, whose annotations javac may not see" | false | '@Introspected class Account extends kotlin.random.Random { public int nextBits(int count) { return 0; } public String getOwner() { return null; } }'
        "an introspection without annotation metadata"    | false   | '@Introspected(annotationMetadata = false) class Account { public String getOwner() { return null; } }'
    }
}
