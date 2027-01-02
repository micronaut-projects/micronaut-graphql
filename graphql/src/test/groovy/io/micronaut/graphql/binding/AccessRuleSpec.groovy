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

import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import spock.lang.Specification

class AccessRuleSpec extends Specification {

    static final Map<String, String> ANNOTATIONS = [
            PermitAll   : "jakarta.annotation.security.PermitAll",
            DenyAll     : "jakarta.annotation.security.DenyAll",
            RolesAllowed: "jakarta.annotation.security.RolesAllowed",
            Secured     : "io.micronaut.security.annotation.Secured"]

    void "#description: #roles is #decision"() {
        expect:
        rule.decide(roles) == decision

        where:
        description           | rule                                                  | roles               | decision
        "permit all"          | new AccessRule(true, false, false, Set.of())          | null                | AccessRule.Decision.ALLOWED
        "deny all"            | new AccessRule(false, true, false, Set.of())          | ["ADMIN"]           | AccessRule.Decision.FORBIDDEN
        "deny all, anonymous" | new AccessRule(false, true, false, Set.of())          | null                | AccessRule.Decision.UNAUTHORIZED
        "authenticated"       | new AccessRule(false, false, true, Set.of())          | []                  | AccessRule.Decision.ALLOWED
        "authenticated"       | new AccessRule(false, false, true, Set.of())          | null                | AccessRule.Decision.UNAUTHORIZED
        "a role"              | new AccessRule(false, false, false, Set.of("ADMIN"))  | ["USER", "ADMIN"]   | AccessRule.Decision.ALLOWED
        "a role"              | new AccessRule(false, false, false, Set.of("ADMIN"))  | ["USER"]            | AccessRule.Decision.FORBIDDEN
        "a role"              | new AccessRule(false, false, false, Set.of("ADMIN"))  | null                | AccessRule.Decision.UNAUTHORIZED
    }

    void "the annotations of a method give its rule: #annotations"() {
        given:
        def metadata = new MutableAnnotationMetadata()
        annotations.each { name, values -> metadata.addDeclaredAnnotation(ANNOTATIONS[name], values == null ? [:] : [value: values as String[]]) }

        expect:
        AccessRule.of(metadata).orElse(null) == rule

        where:
        annotations                                                       | rule
        [:]                                                               | null
        [PermitAll: null]                                                 | new AccessRule(true, false, false, Set.of())
        [DenyAll: null]                                                   | new AccessRule(false, true, false, Set.of())
        [DenyAll: null, RolesAllowed: ["USER"]]                           | new AccessRule(false, true, false, Set.of())
        [RolesAllowed: ["USER", "ADMIN"]]                                 | new AccessRule(false, false, false, Set.of("USER", "ADMIN"))
        [RolesAllowed: []]                                                | new AccessRule(false, true, false, Set.of())
        [Secured: ["USER", "ADMIN"]]                                      | new AccessRule(false, false, false, Set.of("USER", "ADMIN"))
        [Secured: ["isAuthenticated()"]]                                  | new AccessRule(false, false, true, Set.of())
        [Secured: ["isAuthenticated()", "ADMIN"]]                         | new AccessRule(false, false, true, Set.of("ADMIN"))
        [Secured: ["isAnonymous()"]]                                      | new AccessRule(true, false, false, Set.of())
        [Secured: ["denyAll()"]]                                          | new AccessRule(false, true, false, Set.of())
        [Secured: ["isAnonymous()", "denyAll()"]]                         | new AccessRule(false, true, false, Set.of())
        [Secured: []]                                                     | new AccessRule(false, true, false, Set.of())
        [Secured: ["ADMIN"], PermitAll: null]                             | new AccessRule(false, false, false, Set.of("ADMIN"))
    }

    void "the @Secured values that Micronaut Security maps from @RolesAllowed are role names: #secured"() {
        when:
        def rule = AccessRule.of(metadata(secured)).get()

        then:
        rule.decide(["denyAll()"]) == AccessRule.Decision.ALLOWED
        rule.decide(["ADMIN"]) == AccessRule.Decision.FORBIDDEN

        where:
        secured << [["USER", "denyAll()"], ["denyAll()", "USER"]]
    }

    void "@RolesAllowed with a @Secured rule of its own is rejected: #secured"() {
        when:
        AccessRule.of(metadata(secured))

        then:
        ConfigurationException e = thrown()
        e.message.startsWith(AccessRule.MIXED_ANNOTATIONS)

        where:
        // a @Secured with only some of the roles is declared of its own, and would narrow them
        secured << [["USER", "ADMIN"], ["isAnonymous()"], ["USER"], ["denyAll()"], ["USER", "denyAll()", "ADMIN"]]
    }

    private static MutableAnnotationMetadata metadata(List<String> secured) {
        def metadata = new MutableAnnotationMetadata()
        metadata.addDeclaredAnnotation("jakarta.annotation.security.RolesAllowed", [value: ["USER", "denyAll()"] as String[]])
        metadata.addDeclaredAnnotation("io.micronaut.security.annotation.Secured", [value: secured as String[]])
        return metadata
    }

    void "method-level @Secured overrides class-level @PermitAll and @Secured expression strings are rejected"() {
        given:
        def methodWithClassPermitAll = new MutableAnnotationMetadata()
        methodWithClassPermitAll.addAnnotation("jakarta.annotation.security.PermitAll", [:])
        methodWithClassPermitAll.addDeclaredAnnotation("io.micronaut.security.annotation.Secured", [value: ["ADMIN"] as String[]])

        when:
        def rule = AccessRule.of(methodWithClassPermitAll).get()

        then:
        !rule.permitAll()
        rule.roles() == Set.of("ADMIN")
        rule.decide(null) == AccessRule.Decision.UNAUTHORIZED

        when:
        def withExpr = new MutableAnnotationMetadata()
        withExpr.addDeclaredAnnotation("io.micronaut.security.annotation.Secured", [value: ["ADMIN", "#{user.admin}"] as String[]])
        AccessRule.of(withExpr)

        then:
        thrown(ConfigurationException)
    }
}
