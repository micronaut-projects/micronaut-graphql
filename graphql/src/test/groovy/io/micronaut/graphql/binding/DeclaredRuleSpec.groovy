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
package io.micronaut.graphql.binding

import com.fasterxml.jackson.annotation.JsonProperty
import io.micronaut.context.annotation.AliasFor
import io.micronaut.security.annotation.Secured
import jakarta.annotation.security.DenyAll
import jakarta.annotation.security.PermitAll
import jakarta.annotation.security.RolesAllowed
import spock.lang.Specification

import java.lang.annotation.Repeatable
import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy

/**
 * The rule of the annotations that reflection finds, which is that of the annotation metadata.
 */
class DeclaredRuleSpec extends Specification {

    private static final AccessRule ADMIN = new AccessRule(false, false, false, ["ADMIN"] as Set)
    private static final AccessRule PERMIT = new AccessRule(true, false, false, [] as Set)
    private static final AccessRule AUTHENTICATED = new AccessRule(false, false, true, [] as Set)

    void "the rule of #method"() {
        expect:
        DeclaredRule.of(Arrays.asList(Annotated.getDeclaredMethod(method).annotations)) == rule

        where:
        method                      | rule
        "roles"                     | ADMIN
        "secured"                   | ADMIN
        "authenticated"             | AUTHENTICATED
        "anonymous"                 | PERMIT
        "permitted"                 | PERMIT
        "denied"                    | AccessRule.DENY
        "deniedAmongOthers"         | AccessRule.DENY
        "noRoles"                   | AccessRule.DENY
        "byAnnotation"              | ADMIN
        "byAnnotationOfAnnotation"  | ADMIN
        "byAlias"                   | ADMIN
        "byAliasOfOne"              | ADMIN
        "byAliasRatherThanConstant" | ADMIN
        "byAliasWithDefault"        | ADMIN
        "byAliasSetToDefault"       | ADMIN
        "byAliasOfSameName"         | ADMIN
        "byAnnotationWithOwnAlias"  | ADMIN
        "byAliasWithOtherAliases"   | ADMIN
        "byAliasLeftOutAlike"       | PERMIT
        "repeated"                  | ADMIN
        "annotatedWithItself"       | ADMIN
        "repeatedByAlias"           | ADMIN
        "sameTwice"                 | ADMIN
        "rolesAndSecured"           | ADMIN
        // it is not known which one counts, or what the value is
        "different"                 | null
        "repeatedByDifferentAlias"  | null
        "rolesAndOtherSecured"      | null
        "byAliasLeftOut"            | null
        "byAliasOfAnother"          | null
        "byAliasOfAnotherValue"     | null
        "byAliasOfAnotherMember"    | null
        "byAliasOfMissingMember"    | null
        "byAliasOfOtherName"        | null
        "none"                      | null
        "other"                     | null
    }

    void "an annotation that sets the value of an access annotation permits everyone only if the value does: #method"() {
        expect:
        PropertyAccess.access(Annotated.getDeclaredMethod(method)) == access

        where:
        method                      | access
        "byAliasLeftOutAlike"       | PropertyAccess.Access.PERMITTED
        "byAliasThatPermits"        | PropertyAccess.Access.PERMITTED
        "byAliasLeftOut"            | PropertyAccess.Access.RESTRICTED
        "byAliasOfAnother"          | PropertyAccess.Access.RESTRICTED
        "byAlias"                   | PropertyAccess.Access.RESTRICTED
        "deniedAmongOthers"         | PropertyAccess.Access.RESTRICTED
        "anonymous"                 | PropertyAccess.Access.PERMITTED
        "other"                     | PropertyAccess.Access.NONE
    }

    void "an annotation that sets the value of an access annotation restricts, whatever that is: #annotation.simpleName"() {
        expect:
        PropertyAccess.access(annotation) == access

        where:
        annotation       | access
        Roles            | PropertyAccess.Access.RESTRICTED
        Role             | PropertyAccess.Access.RESTRICTED
        ByName           | PropertyAccess.Access.RESTRICTED
        AnyoneOr         | PropertyAccess.Access.RESTRICTED
        RolesOfAnother   | PropertyAccess.Access.RESTRICTED
        OfMissing        | PropertyAccess.Access.NONE
        Named            | PropertyAccess.Access.NONE
    }

    static class Annotated {
        @RolesAllowed("ADMIN") void roles() { }

        @Secured("ADMIN") void secured() { }

        @Secured("isAuthenticated()") void authenticated() { }

        @Secured("isAnonymous()") void anonymous() { }

        @PermitAll void permitted() { }

        @DenyAll void denied() { }

        @Secured(["ADMIN", "denyAll()"]) void deniedAmongOthers() { }

        @RolesAllowed([]) void noRoles() { }

        @Admins void byAnnotation() { }

        @Managers void byAnnotationOfAnnotation() { }

        @Roles(roles = "ADMIN") void byAlias() { }

        @Role(role = "ADMIN") void byAliasOfOne() { }

        @AnyoneOr("ADMIN") void byAliasRatherThanConstant() { }

        @AnyoneOr void byAliasLeftOut() { }

        @ByName("ADMIN") void byAliasWithDefault() { }

        @Granted(role = "ADMIN") void byAliasSetToDefault() { }

        @SameName("ADMIN") void byAliasOfSameName() { }

        @Administrators(name = "a") void byAnnotationWithOwnAlias() { }

        @NamedRoles(roles = "ADMIN", name = "a", reason = "b") void byAliasWithOtherAliases() { }

        @RolesAllowed("USER") @RuledByAnother("ADMIN") void byAliasOfAnotherValue() { }

        @Ruled void byAliasLeftOutAlike() { }

        @AnyoneOr("isAnonymous()") void byAliasThatPermits() { }

        @Because(reason = "ADMIN") void byAliasOfMissingMember() { }

        @OtherName(name = "ADMIN") void byAliasOfOtherName() { }

        @RolesOfAnother(roles = "ADMIN") void byAliasOfAnother() { }

        @Counted(count = 1) void byAliasOfAnotherMember() { }

        @Needs("a") @Needs("b") void repeated() { }

        @Recursive void annotatedWithItself() { }

        @For("ADMIN") @For("ADMIN") void repeatedByAlias() { }

        @For("ADMIN") @For("USER") void repeatedByDifferentAlias() { }

        @Admins @RolesAllowed("ADMIN") void sameTwice() { }

        @Admins @Users void different() { }

        @RolesAllowed("ADMIN") @Secured("ADMIN") void rolesAndSecured() { }

        @RolesAllowed("ADMIN") @Secured("isAuthenticated()") void rolesAndOtherSecured() { }

        void none() { }

        @Deprecated @Named(name = "a") void other() { }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @RolesAllowed("ADMIN")
    static @interface Admins {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @RolesAllowed("USER")
    static @interface Users {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Admins
    static @interface Managers {
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface Roles {
        @AliasFor(annotation = RolesAllowed, member = "value")
        String[] roles()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface Role {
        @AliasFor(annotation = Secured, member = "value")
        String role()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface ByName {
        @AliasFor(annotationName = "jakarta.annotation.security.RolesAllowed", member = "value")
        String[] value() default []
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Secured("isAnonymous()")
    static @interface AnyoneOr {
        @AliasFor(annotation = Secured, member = "value")
        String[] value() default []
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface Granted {
        @AliasFor(annotation = RolesAllowed, member = "value")
        String role() default "ADMIN"
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface SameName {
        @AliasFor(annotation = RolesAllowed)
        String[] value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface OtherName {
        @AliasFor(annotation = RolesAllowed)
        String[] name()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface Because {
        @AliasFor(annotation = RolesAllowed, member = "reason")
        String reason()
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Secured("isAnonymous()")
    static @interface Ruled {
        @AliasFor(annotation = Secured, member = "value")
        String[] value() default ["isAnonymous()"]
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Ruled
    static @interface RuledByAnother {
        @AliasFor(annotation = Ruled, member = "value")
        String[] value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    @RolesAllowed("ADMIN")
    static @interface Administrators {
        @AliasFor(member = "value")
        String name() default ""

        String value() default ""
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface NamedRoles {
        @AliasFor(annotation = RolesAllowed, member = "value")
        String[] roles()

        @AliasFor(annotation = JsonProperty, member = "value")
        String name()

        @AliasFor(annotationName = "example.Missing", member = "value")
        String reason()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface RolesOfAnother {
        @AliasFor(annotation = Roles, member = "roles")
        String[] roles()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface Counted {
        @AliasFor(annotation = RolesAllowed, member = "value")
        int count()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface OfMissing {
        @AliasFor(annotationName = "example.Missing", member = "value")
        String value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface Named {
        @AliasFor(member = "value")
        String name() default ""

        String value() default ""
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Recursive
    @RolesAllowed("ADMIN")
    static @interface Recursive {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(ForAll)
    @RolesAllowed("ADMIN")
    static @interface For {
        @AliasFor(annotation = RolesAllowed, member = "value")
        String value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface ForAll {
        For[] value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Repeatable(NeedsAll)
    @RolesAllowed("ADMIN")
    static @interface Needs {
        String value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface NeedsAll {
        Needs[] value()
    }
}
