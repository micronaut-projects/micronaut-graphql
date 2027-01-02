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

import graphql.ExecutionInput
import graphql.GraphQL
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.BeanProperty
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLAccessChecked
import io.micronaut.graphql.binding.PropertyAccess
import io.micronaut.graphql.security.GraphQLRolesResolver

/**
 * Who may read a property of an introspection that the Java compiler makes, which has the access annotations
 * of the getter, the setter and the field as those of the property.
 */
class PropertyAccessOfIntrospectionSpec extends AbstractTypeElementSpec {

    void "#description: #readers may read it, and the introspection is marked as checked: #checked"() {
        given:
        BeanIntrospection<?> introspection = buildBeanIntrospection('test.Account', """
            package test;

            import io.micronaut.context.annotation.AliasFor;
            import io.micronaut.core.annotation.AccessorsStyle;
            import io.micronaut.core.annotation.Creator;
            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.security.annotation.Secured;
            import jakarta.annotation.security.PermitAll;
            import jakarta.annotation.security.RolesAllowed;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;

            @Retention(RetentionPolicy.RUNTIME) @RolesAllowed("ADMIN") @interface Admin {}
            @Retention(RetentionPolicy.RUNTIME) @RolesAllowed("USER") @interface User {}
            @Retention(RetentionPolicy.RUNTIME) @PermitAll @interface Everyone {}
            @Retention(RetentionPolicy.CLASS) @RolesAllowed("ADMIN") @interface CompiledAdmin {}
            @Retention(RetentionPolicy.CLASS) @PermitAll @interface CompiledEveryone {}
            @Retention(RetentionPolicy.RUNTIME) @interface Access { @AliasFor(annotation = RolesAllowed.class, member = "value") String[] roles(); }
            @Retention(RetentionPolicy.RUNTIME) @RolesAllowed("USER") @interface UserAccess { @AliasFor(annotation = RolesAllowed.class, member = "value") String[] roles(); }
            @Retention(RetentionPolicy.RUNTIME) @Secured("ADMIN") @interface SecuredAdmin {}
            @Retention(RetentionPolicy.RUNTIME) @Admin @interface Boss {}
            @Retention(RetentionPolicy.RUNTIME) @RolesAllowed("ADMIN") @interface DescribedAdmin { @AliasFor(annotation = com.fasterxml.jackson.annotation.JsonPropertyDescription.class, member = "value") String description(); }
            @Retention(RetentionPolicy.RUNTIME) @interface Granted { @AliasFor(annotation = RolesAllowed.class, member = "value") String role() default "ADMIN"; }
            @Retention(RetentionPolicy.RUNTIME) @Secured("isAnonymous()") @interface Ruled { @AliasFor(annotation = Secured.class, member = "value") String[] value() default "isAnonymous()"; }
            @Retention(RetentionPolicy.RUNTIME) @AccessorsStyle(readPrefixes = "fetch", writePrefixes = "store") @interface Styled {}
            @Retention(RetentionPolicy.RUNTIME) @Introspected(accessKind = Introspected.AccessKind.FIELD) @interface FieldModel {}
            @Retention(RetentionPolicy.CLASS) @Introspected(accessKind = Introspected.AccessKind.FIELD) @interface CompiledFieldModel {}
            @Retention(RetentionPolicy.CLASS) @Introspected(accessKind = Introspected.AccessKind.FIELD, visibility = Introspected.Visibility.ANY) @interface CompiledPrivateModel {}
            @Retention(RetentionPolicy.RUNTIME) @java.lang.annotation.Inherited @RolesAllowed("ADMIN") @interface InheritedAdmin {}

            $source
            """)

        def constructor = introspection.beanType.getDeclaredConstructor()
        constructor.accessible = true
        Object account = constructor.newInstance()

        when:
        List<String> found = ["nobody", "USER", "ADMIN", "BOTH"].findAll { String reader ->
            List<String> roles = reader == "nobody" ? null : reader == "BOTH" ? ["USER", "ADMIN"] : [reader]
            read(introspection, account, { request, context -> roles } as GraphQLRolesResolver) in ["gold", "24"]
        }

        then:
        found == readers
        introspection.hasDeclaredAnnotation(GraphQLAccessChecked) == checked

        where:
        description | readers | checked | source
        // the setter says nothing about who may read
        "a setter that everyone may call, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected @RolesAllowed("ADMIN") class Account { public String getContent() { return "gold"; } @PermitAll public void setContent(String content) { } }'
        "a setter of users, in a type of admins" | ["BOTH"] | false | '@Introspected @RolesAllowed("ADMIN") class Account { public String getContent() { return "gold"; } @RolesAllowed("USER") public void setContent(String content) { } }'
        "a setter with another prefix that everyone may call, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected @io.micronaut.core.annotation.AccessorsStyle(writePrefixes = "with") @RolesAllowed("ADMIN") class Account { public String getContent() { return "gold"; } @PermitAll public void withContent(String content) { } }'
        "a setter that everyone may call, in a type whose interface is of admins" | [] | false | '@RolesAllowed("ADMIN") interface Locked {} @Introspected class Account implements Locked { public String getContent() { return "gold"; } @PermitAll public void setContent(String content) { } }'
        "a setter that everyone may call, with a getter of admins in an interface" | [] | false | 'interface Owned { @RolesAllowed("ADMIN") String getContent(); } @Introspected class Account implements Owned { public String getContent() { return "gold"; } @PermitAll public void setContent(String content) { } }'
        "a setter that everyone may call, with an inherited getter of admins" | [] | false | 'interface Owned { @Secured("ADMIN") String getContent(); } @Introspected class Account implements Owned { public String getContent() { return "gold"; } @Secured("isAnonymous()") public void setContent(String content) { } }'
        "a setter of admins, with a getter of admins in an interface, which a class does not inherit" | ["ADMIN", "BOTH"] | false | 'interface Owned { @RolesAllowed("ADMIN") String getContent(); } @Introspected class Account implements Owned { public String getContent() { return "gold"; } @RolesAllowed("ADMIN") public void setContent(String content) { } }'
        "a setter of admins, with a getter of admins in an interface, in a type of users" | ["BOTH"] | false | 'interface Owned { @RolesAllowed("ADMIN") String getContent(); } @Introspected @RolesAllowed("USER") class Account implements Owned { public String getContent() { return "gold"; } @RolesAllowed("ADMIN") public void setContent(String content) { } }'
        "a setter of users beside a field of admins" | [] | false | '@Introspected class Account { @Admin private String content; public String getContent() { return "gold"; } @RolesAllowed("USER") public void setContent(String content) { } }'
        "a setter of users beside a getter of admins, by another annotation" | [] | false | '@Introspected class Account { @Admin public String getContent() { return "gold"; } @RolesAllowed("USER") public void setContent(String content) { } }'
        "a setter of admins" | ["ADMIN", "BOTH"] | false | '@Introspected class Account { public String getContent() { return "gold"; } @RolesAllowed("ADMIN") public void setContent(String content) { } }'
        "a setter that everyone may call" | ["nobody", "USER", "ADMIN", "BOTH"] | false | '@Introspected class Account { public String getContent() { return "gold"; } @PermitAll public void setContent(String content) { } }'
        // the getter does not read the annotated field of its superclass
        "a field that everyone may read, whose getter a type of admins overrides" | ["ADMIN", "BOTH"] | false | 'class Owned { @Everyone private String content; public String getContent() { return "straw"; } } @Introspected @RolesAllowed("ADMIN") class Account extends Owned { @Override public String getContent() { return "gold"; } }'
        "a field of users, whose getter a type of admins overrides" | ["BOTH"] | false | 'class Owned { @User private String content; public String getContent() { return "straw"; } } @Introspected @RolesAllowed("ADMIN") class Account extends Owned { @Override public String getContent() { return "gold"; } }'
        "a field of admins, whose getter a type overrides" | ["ADMIN", "BOTH"] | false | 'class Owned { @Admin private String content; public String getContent() { return "straw"; } } @Introspected class Account extends Owned { @Override public String getContent() { return "gold"; } }'
        "a setter and a parameter of users, in a type of admins" | ["BOTH"] | false | '@Introspected @RolesAllowed("ADMIN") class Account { Account() { this(null); } @Creator Account(@User String content) { } public String getContent() { return "gold"; } @User public void setContent(String content) { } }'
        "a setter that everyone may call, with such a getter in an interface, in a type of admins" | ["ADMIN", "BOTH"] | false | 'interface Owned { @PermitAll String getContent(); } @Introspected @RolesAllowed("ADMIN") class Account implements Owned { public String getContent() { return "gold"; } @PermitAll public void setContent(String content) { } }'
        // the annotation of the type takes precedence over one that it inherits, unless it permits more
        "a type of admins, whose superclass is of users" | ["ADMIN", "BOTH"] | true | '@Secured("USER") class Owned { } @Introspected @SecuredAdmin class Account extends Owned { public String getContent() { return "gold"; } }'
        "a type of admins, whose superclass everyone may read" | ["ADMIN", "BOTH"] | true | '@Secured("isAnonymous()") class Owned { } @Introspected @SecuredAdmin class Account extends Owned { public String getContent() { return "gold"; } }'
        "a type that everyone may read, whose superclass is of users" | ["USER", "BOTH"] | true | '@Secured("USER") class Owned { } @Introspected @PermitAll class Account extends Owned { public String getContent() { return "gold"; } }'
        // the introspection does not carry an annotation that restricts the property, which its type permits to others
        "a getter of admins in an interface, in a type of users" | [] | false | 'interface Owned { @RolesAllowed("ADMIN") String getContent(); } @Introspected @RolesAllowed("USER") class Account implements Owned { public String getContent() { return "gold"; } }'
        "a getter of admins in an interface, in a type of everyone" | [] | false | 'interface Owned { @RolesAllowed("ADMIN") String getContent(); } @Introspected @PermitAll class Account implements Owned { public String getContent() { return "gold"; } }'
        "a parameter of admins, in a type of users" | [] | false | '@Introspected @RolesAllowed("USER") class Account { Account() { this(null); } @Creator Account(@Admin String content) { } public String getContent() { return "gold"; } }'
        "a parameter of admins for the compiler only, in a type of users" | [] | false | '@Introspected @RolesAllowed("USER") class Account { Account() { } @Creator Account(@CompiledAdmin String content) { } public String getContent() { return "gold"; } }'
        "a getter of users in an interface and a setter that everyone may call, in a type of admins" | [] | false | 'interface Owned { @RolesAllowed("USER") String getContent(); } @Introspected @RolesAllowed("ADMIN") class Account implements Owned { public String getContent() { return "gold"; } @PermitAll public void setContent(String content) { } }'
        "a parameter of another property, in a type of users" | ["USER", "BOTH"] | true | '@Introspected @RolesAllowed("USER") class Account { Account() { } @Creator Account(@Admin String label) { } @RolesAllowed("ADMIN") public String getLabel() { return "label"; } public String getContent() { return "gold"; } }'
        // the annotation of the getter takes precedence
        "a getter of admins and a setter of users" | ["ADMIN", "BOTH"] | false | '@Introspected class Account { @RolesAllowed("ADMIN") public String getContent() { return "gold"; } @RolesAllowed("USER") public void setContent(String content) { } }'
        "a getter of users and a setter of admins" | ["USER", "BOTH"] | false | '@Introspected class Account { @RolesAllowed("USER") public String getContent() { return "gold"; } @RolesAllowed("ADMIN") public void setContent(String content) { } }'
        "a getter of admins beside one of users that takes an argument" | ["ADMIN", "BOTH"] | true | '@Introspected class Account { @RolesAllowed("ADMIN") public String getContent() { return "gold"; } @RolesAllowed("USER") public String getContent(String key) { return key; } }'
        "a getter of admins beside another method of users" | ["ADMIN", "BOTH"] | true | '@Introspected class Account { @RolesAllowed("ADMIN") public String getContent() { return "gold"; } @RolesAllowed("USER") public void open(String key) { } }'
        "a getter of admins and a setter that everyone may call" | ["ADMIN", "BOTH"] | false | '@Introspected class Account { @RolesAllowed("ADMIN") public String getContent() { return "gold"; } @PermitAll public void setContent(String content) { } }'
        "a getter and a setter with the same annotation" | ["ADMIN", "BOTH"] | true | '@Introspected class Account { @Admin public String getContent() { return "gold"; } @Admin public void setContent(String content) { } }'
        "a field and a setter with the same annotation" | ["ADMIN", "BOTH"] | false | '@Introspected class Account { @Admin private String content; public String getContent() { return "gold"; } @Admin public void setContent(String content) { } }'
        "a field of admins" | ["ADMIN", "BOTH"] | true | '@Introspected class Account { @Admin private String content; public String getContent() { return "gold"; } }'
        "a getter that everyone may call, in a type of admins" | ["nobody", "USER", "ADMIN", "BOTH"] | true | '@Introspected @RolesAllowed("ADMIN") class Account { private String content; @PermitAll public String getContent() { return "gold"; } public void setContent(String content) { } }'
        "a getter that everyone may call, of admins in an interface" | ["nobody", "USER", "ADMIN", "BOTH"] | false | 'interface Owned { @RolesAllowed("ADMIN") String getContent(); } @Introspected class Account implements Owned { @PermitAll public String getContent() { return "gold"; } }'
        "a getter of users, in a type of admins" | ["USER", "BOTH"] | true | '@Introspected @RolesAllowed("ADMIN") class Account { @RolesAllowed("USER") public String getContent() { return "gold"; } }'
        "a getter that inherits its annotation" | ["ADMIN", "BOTH"] | true | 'interface Owned { @Secured("ADMIN") String getContent(); } @Introspected class Account implements Owned { public String getContent() { return "gold"; } }'
        "a getter that inherits its annotation, beside a setter with it" | ["ADMIN", "BOTH"] | true | 'interface Owned { @Secured("ADMIN") String getContent(); } @Introspected class Account implements Owned { public String getContent() { return "gold"; } @Secured("ADMIN") public void setContent(String content) { } }'
        // the same rule on more than one element
        "a getter and a setter with the same rule by another annotation" | ["ADMIN", "BOTH"] | true | '@Introspected class Account { @Admin public String getContent() { return "gold"; } @RolesAllowed("ADMIN") public void setContent(String content) { } }'
        "a getter of users in an interface, in a type of users" | ["USER", "BOTH"] | false | 'interface Owned { @RolesAllowed("USER") String getContent(); } @Introspected @RolesAllowed("USER") class Account implements Owned { public String getContent() { return "gold"; } }'
        "a getter of users in a superclass, in a type of users" | ["USER", "BOTH"] | false | 'class Owned { @User public String getContent() { return "straw"; } } @Introspected @RolesAllowed("USER") class Account extends Owned { @Override public String getContent() { return "gold"; } }'
        "a parameter of users, in a type of users" | ["USER", "BOTH"] | false | '@Introspected @RolesAllowed("USER") class Account { Account() { this(null); } @Creator Account(@User String content) { } public String getContent() { return "gold"; } }'
        "getters of users and of admins in two interfaces" | [] | false | 'interface Owned { @Secured("USER") String getContent(); } interface Locked { @RolesAllowed("ADMIN") String getContent(); } @Introspected class Account implements Owned, Locked { public String getContent() { return "gold"; } }'
        // the nearest field is not the one that the getter of the superclass reads
        "a field of users, which hides the field of admins that the getter reads" | [] | false | 'class Owned { @Admin private String content; public String getContent() { return "gold"; } } @Introspected class Account extends Owned { @User private String content; }'
        "a field of a superclass that everyone may read beside an inherited getter of admins" | [] | false | 'interface Owned { @Secured("ADMIN") String getContent(); } class Base { @Everyone protected String content; } @Introspected class Account extends Base implements Owned { public String getContent() { return "gold"; } }'
        // only the compiler sees the annotation
        "a setter that everyone may call for the compiler only, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected @RolesAllowed("ADMIN") class Account { public String getContent() { return "gold"; } @CompiledEveryone public void setContent(String content) { } }'
        "a getter that everyone may call for the compiler only, in a type of admins" | ["nobody", "USER", "ADMIN", "BOTH"] | true | '@Introspected @RolesAllowed("ADMIN") class Account { @CompiledEveryone public String getContent() { return "gold"; } }'
        "a getter that everyone may call for the compiler only, in a type of admins that is not checked" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("ADMIN") class Account implements Unchecked { public String getLabel() { return "label"; } @CompiledEveryone public String getContent() { return "gold"; } }'
        // an introspection has the value of one of them only
        "a getter of users and of admins, each by an annotation" | [] | false | '@Introspected class Account { @User @Admin public String getContent() { return "gold"; } }'
        "a getter of users and of admins, by an annotation of an annotation" | [] | false | '@Introspected class Account { @User @Boss public String getContent() { return "gold"; } }'
        "a getter of admins, by an annotation and directly" | ["ADMIN", "BOTH"] | true | '@Introspected class Account { @Admin @RolesAllowed("ADMIN") public String getContent() { return "gold"; } }'
        // an annotation sets the rule of another one
        "a getter of admins by an alias that is set to its default, in a type of users that is not checked" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } @Granted(role = "ADMIN") public String getContent() { return "gold"; } }'
        "a getter that everyone may call by an alias that is left out, in a type of users that is not checked" | ["nobody", "USER", "ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } @Ruled public String getContent() { return "gold"; } }'
        "a getter of admins by an alias" | ["ADMIN", "BOTH"] | true | '@Introspected class Account { @Access(roles = "ADMIN") public String getContent() { return "gold"; } }'
        "a getter of admins by an alias, in a type of users that is not checked" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } @Access(roles = "ADMIN") public String getContent() { return "gold"; } }'
        "a getter of admins whose annotation sets another one, too, in a type of users that is not checked" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } @DescribedAdmin(description = "what it has") public String getContent() { return "gold"; } }'
        "a getter of admins by an alias in an interface" | [] | false | 'interface Owned { @Access(roles = "ADMIN") String getContent(); } @Introspected class Account implements Owned { public String getContent() { return "gold"; } }'
        "a getter of admins by an alias in an interface, in a type of users" | [] | false | 'interface Owned { @UserAccess(roles = "ADMIN") String getContent(); } @Introspected @RolesAllowed("USER") class Account implements Owned { public String getContent() { return "gold"; } }'
        // a getter with another prefix, by an annotation of an annotation
        "a getter of admins with another prefix in an interface" | [] | false | 'interface Owned { @RolesAllowed("ADMIN") String fetchContent(); } @Introspected @Styled class Account implements Owned { public String fetchContent() { return "gold"; } }'
        "a setter with another prefix that everyone may call, in a type of admins, both by an annotation" | ["ADMIN", "BOTH"] | false | '@Introspected @Styled @RolesAllowed("ADMIN") class Account { public String fetchContent() { return "gold"; } @PermitAll public void storeContent(String content) { } }'
        // another method has the name of the property
        "a getter of admins beside a method that is not read, in a type of users" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } @RolesAllowed("ADMIN") public String getContent() { return content(); } private String content() { return "gold"; } }'
        "a getter that everyone may call beside a method that is not read, in a type of users" | ["nobody", "USER", "ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } @PermitAll public String getContent() { return content(); } public String content() { return "gold"; } }'
        // the getter is read, rather than the field beside it
        "a getter of admins beside a field that may be read without one, in a type of users" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected(accessKind = {Introspected.AccessKind.FIELD, Introspected.AccessKind.METHOD}) @RolesAllowed("USER") class Account implements Unchecked { public String content = "straw"; public String getLabel() { return "label"; } @RolesAllowed("ADMIN") public String getContent() { return "gold"; } }'
        "a getter of admins beside a deprecated method that is not read, in a type of users" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } @RolesAllowed("ADMIN") public String getContent() { return "gold"; } @Deprecated public String content() { return "straw"; } }'
        "a getter of admins beside a field of another type that is not read, in a type of users" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } protected Object content = "straw"; @RolesAllowed("ADMIN") public String getContent() { return "gold"; } }'
        // it is not checked, so that the fetcher looks for what has the annotation
        "a getter without an annotation in a type of admins that is not checked, whose interface is of users" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @RolesAllowed("USER") interface Owned { } @Introspected @RolesAllowed("ADMIN") class Account implements Owned, Unchecked { public String getLabel() { return "label"; } public String getContent() { return "gold"; } }'
        "a setter of admins in a type of users, whose superclass is of admins" | ["BOTH"] | false | '@Secured("ADMIN") class Owned { } @Introspected @RolesAllowed("USER") class Account extends Owned { public String getContent() { return "gold"; } @RolesAllowed("ADMIN") public void setContent(String content) { } }'
        "a parameter that everyone may set, in a type of admins" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("ADMIN") class Account implements Unchecked { Account() { this(null); } @Creator Account(@Everyone String content) { } public String getLabel() { return "label"; } public String getContent() { return "gold"; } }'
        "a field of admins beside a getter without one, in a type of users that is not checked" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } @Admin private String content; public String getContent() { return "gold"; } }'
        "a field of admins with an inherited annotation, whose getter a type of users overrides" | ["BOTH"] | false | 'class Owned { @InheritedAdmin private String content; public String getContent() { return "straw"; } } @Introspected @RolesAllowed("USER") class Account extends Owned { @Override public String getContent() { return "gold"; } }'
        "a getter that inherits its annotation of admins, in a type of users that is not checked" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } interface Owned { @Secured("ADMIN") String getContent(); } @Introspected @RolesAllowed("USER") class Account implements Owned, Unchecked { public String getLabel() { return "label"; } public String getContent() { return "gold"; } }'
        "a getter of admins beside a private field of another type, in a type of users that is not checked" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected(accessKind = {Introspected.AccessKind.METHOD, Introspected.AccessKind.FIELD}) @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } private Object content; @RolesAllowed("ADMIN") public String getContent() { return "gold"; } }'
        "a getter of admins beside a field of users of another type that is not read, in a type of users" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String getLabel(); } @Introspected @RolesAllowed("USER") class Account implements Unchecked { public String getLabel() { return "label"; } @User protected Object content; @RolesAllowed("ADMIN") public String getContent() { return "gold"; } }'
        "an accessor of admins beside a getter of a record, in one of users that is not checked" | ["ADMIN", "BOTH"] | false | 'interface Unchecked { @RolesAllowed("ADMIN") String label(); } @Introspected @RolesAllowed("USER") record Account(String content, String label) implements Unchecked { Account() { this("gold", "label"); } @RolesAllowed("ADMIN") public String content() { return content; } public String getContent() { return "straw"; } }'
        "a method of the name of the property beside a getter that everyone may call, in a type of admins whose prefix is empty" | ["ADMIN", "BOTH"] | false | '@Introspected @io.micronaut.core.annotation.AccessorsStyle(readPrefixes = "", writePrefixes = "") @RolesAllowed("ADMIN") class Account { public String content() { return "gold"; } @PermitAll public void content(String content) { } @PermitAll public String getContent() { return "straw"; } }'
        "a field beside a method of its name and a setter that everyone may call, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected(accessKind = {Introspected.AccessKind.METHOD, Introspected.AccessKind.FIELD}) @RolesAllowed("ADMIN") class Account { public String content = "gold"; @PermitAll public String content() { return "straw"; } @PermitAll public void setContent(String content) { } }'
        "a field beside a setter and a method that everyone may call and that is no getter, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected(accessKind = {Introspected.AccessKind.METHOD, Introspected.AccessKind.FIELD}) @RolesAllowed("ADMIN") class Account { public String content = "gold"; @PermitAll @jakarta.annotation.PreDestroy public String getContent() { return "straw"; } @PermitAll public void setContent(String content) { } }'
        "a field that an annotation for the compiler tells to read, beside a getter and a setter that everyone may call, in a type of admins" | ["ADMIN", "BOTH"] | false | '@CompiledFieldModel @RolesAllowed("ADMIN") class Account { public String content = "gold"; @PermitAll public String getContent() { return "straw"; } @PermitAll public void setContent(String content) { } }'
        "a private field that an annotation for the compiler tells to read, beside such a getter and setter, in a type of admins" | ["ADMIN", "BOTH"] | false | '@CompiledPrivateModel @RolesAllowed("ADMIN") class Account { private String content = "gold"; @PermitAll public String getContent() { return "straw"; } @PermitAll public void setContent(String content) { } }'
        // the field is read, rather than the getter beside it
        "a field of another type than a getter that everyone may call, which a setter replaces, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected(accessKind = {Introspected.AccessKind.METHOD, Introspected.AccessKind.FIELD}) @RolesAllowed("ADMIN") class Account { @PermitAll public void setContent(Integer content) { } public Integer content = 24; @PermitAll public String getContent() { return "straw"; } }'
        "a field of another type than such a getter, that an annotation tells to read" | ["ADMIN", "BOTH"] | false | '@Introspected @RolesAllowed("ADMIN") class Account { @PermitAll public void setContent(Integer content) { } @Introspected.Property public Integer content = 24; @PermitAll public String getContent() { return "straw"; } }'
        "a field of a configuration of another type than a getter that everyone may call, which a setter replaces, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected @io.micronaut.context.annotation.ConfigurationProperties("account") @RolesAllowed("ADMIN") class Account { @PermitAll public void setContent(Integer content) { } protected Integer content = 24; @PermitAll public String getContent() { return "straw"; } }'
        "a field beside a method that everyone may call and that is no getter, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected(accessKind = {Introspected.AccessKind.METHOD, Introspected.AccessKind.FIELD}) @RolesAllowed("ADMIN") class Account { public String content = "gold"; @PermitAll @jakarta.annotation.PreDestroy public String getContent() { return "straw"; } }'
        "a field that an annotation tells to read, beside a getter that everyone may call, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected @FieldModel @RolesAllowed("ADMIN") class Account { public String content = "gold"; @PermitAll public String getContent() { return "straw"; } }'
        "a field beside a private getter that everyone may call, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected @RolesAllowed("ADMIN") class Account { @Introspected.Property public String content = "gold"; @PermitAll private String getContent() { return "straw"; } }'
        "a private field that may be read, beside a getter that everyone may call, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected(accessKind = Introspected.AccessKind.FIELD, visibility = Introspected.Visibility.ANY) @RolesAllowed("ADMIN") class Account { private String content = "gold"; @PermitAll public String getContent() { return "straw"; } }'
        "a field beside a getter that everyone may call, in a type of admins" | ["ADMIN", "BOTH"] | false | '@Introspected(accessKind = Introspected.AccessKind.FIELD) @RolesAllowed("ADMIN") class Account { public String content = "gold"; @PermitAll public String getContent() { return "straw"; } }'
        "a field beside a getter of users, in a type of admins" | ["BOTH"] | false | '@Introspected(accessKind = Introspected.AccessKind.FIELD) @RolesAllowed("ADMIN") class Account { public String content = "gold"; @RolesAllowed("USER") public String getContent() { return "straw"; } }'
        "a field beside a getter of users, in a type whose interface is of admins" | [] | false | '@RolesAllowed("ADMIN") interface Locked {} @Introspected(accessKind = Introspected.AccessKind.FIELD) class Account implements Locked { public String content = "gold"; @RolesAllowed("USER") public String getContent() { return "straw"; } }'
        "a field of admins beside a getter of users" | [] | false | '@Introspected(accessKind = Introspected.AccessKind.FIELD) class Account { @Admin public String content = "gold"; @RolesAllowed("USER") public String getContent() { return "straw"; } }'
        "a field beside a getter of admins" | ["ADMIN", "BOTH"] | false | '@Introspected(accessKind = Introspected.AccessKind.FIELD) class Account { public String content = "gold"; @RolesAllowed("ADMIN") public String getContent() { return "straw"; } }'
        "a field that everyone may read, in a type of admins" | ["nobody", "USER", "ADMIN", "BOTH"] | true | '@Introspected(accessKind = Introspected.AccessKind.FIELD) @RolesAllowed("ADMIN") class Account { @Everyone public String content = "gold"; public String getContent() { return "straw"; } }'
    }

    void "the introspection of a supertype that is checked tells what permits a property, unless the class overrides it: #type"() {
        given: "an annotation that reflection does not find"
        BeanIntrospection<?> introspection = buildBeanIntrospection("test.Account", """
            package test;

            import io.micronaut.core.annotation.Introspected;
            import jakarta.annotation.security.PermitAll;
            import jakarta.annotation.security.RolesAllowed;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;

            @Retention(RetentionPolicy.CLASS) @PermitAll @interface CompiledEveryone {}

            @Introspected
            class Account {
                @CompiledEveryone public String getContent() { return "gold"; }
            }

            @RolesAllowed("ADMIN")
            class Inheriting extends Account {
            }

            @RolesAllowed("ADMIN")
            class Overriding extends Account {
                @Override public String getContent() { return "gold"; }
            }
            """)
        BeanProperty<?, ?> property = introspection.getRequiredProperty("content", String)
        Class<?> subtype = introspection.beanType.classLoader.loadClass("test." + type)

        expect:
        introspection.hasDeclaredAnnotation(GraphQLAccessChecked)
        PropertyAccess.isRestricted(subtype, "content", property) == restricted

        where:
        type         | restricted
        "Inheriting" | false
        "Overriding" | true
    }

    /**
     * Reads the property as the default data fetcher does, which does not find an introspection of the class
     * loader of a test.
     */
    private static Object read(BeanIntrospection<?> introspection, Object account, GraphQLRolesResolver resolver) {
        BeanProperty<?, ?> property = introspection.getProperty("content").get()
        PropertyAccess access = PropertyAccess.of(introspection, property,
                { PropertyAccess.isRestricted(introspection.beanType, "content", null) ? PropertyAccess.denyAll() : null })
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", builder -> builder.dataFetcher("content", env ->
                        access?.check(resolver, env) ?: property.get(account)))
                .build()
        GraphQL graphQL = GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { content: String }"), wiring)).build()
        String query = "{ content }"
        def result = graphQL.execute(ExecutionInput.newExecutionInput(query)
                .graphQLContext([(GraphQLRequest): GraphQLRequest.builder(query).build()]).build())
        assert result.errors*.path == (result.data.content == null ? [["content"]] : [])
        // a fetcher that fails gives no value either
        assert result.errors.every { it.errorType in [GraphQLErrorType.FORBIDDEN, GraphQLErrorType.UNAUTHORIZED] }
        result.data.content
    }
}
