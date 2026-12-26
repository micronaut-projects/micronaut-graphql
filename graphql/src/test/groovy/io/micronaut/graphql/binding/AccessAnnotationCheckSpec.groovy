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

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.binding.access.PackagePrivateAudit
import io.micronaut.graphql.security.GraphQLRolesResolver
import io.micronaut.runtime.context.scope.Refreshable
import io.micronaut.security.annotation.Secured
import jakarta.annotation.security.DenyAll
import jakarta.annotation.security.PermitAll
import jakarta.annotation.security.RolesAllowed
import jakarta.inject.Singleton
import spock.lang.Specification

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy

/**
 * The access annotations that the resolver methods of beans compiled without the GraphQL
 * annotation processor, as those of this spec are, do not inherit.
 */
class AccessAnnotationCheckSpec extends Specification {

    void "an access annotation of a method that a resolver method overrides, and does not inherit, fails at startup: #bean.simpleName"() {
        when:
        start(bean, roles)

        then:
        def e = thrown(ConfigurationException)
        e.message == "The access annotation of " + type.name + "." + method + ", which the resolver method String " + signature + " of " + bean.name + " overrides, does not apply to it," +
                " as the annotation is not inherited. Put an access annotation on the resolver method"

        where:
        bean                      | type             | method    | signature         | roles
        ImplementedMethod         | RestrictedMethod | "audit"   | "audit()"         | true
        ImplementedMethod         | RestrictedMethod | "audit"   | "audit()"         | false
        OverriddenMethod          | RestrictedBase   | "audit"   | "audit()"         | true
        GenericMethod             | GenericBase      | "audit"   | "audit(String of)" | true
        ProxiedMethod             | RestrictedMethod | "audit"   | "audit()"         | true
        MethodOfRestrictedBean    | RestrictedMethod | "audit"   | "audit()"         | true
        // a method of a Groovy class inherits annotations only with @Override
        WithoutOverride           | SecuredMethod    | "audit"   | "audit()"         | true
        // of another package, by way of a public method that overrides it there
        OverriddenByWayOfPublic   | PackagePrivateAudit | "audit" | "audit()"        | true
    }

    void "an access annotation of a superclass or an interface that a bean does not inherit fails at startup: #bean.simpleName"() {
        when:
        start(bean, true)

        then:
        def e = thrown(ConfigurationException)
        e.message == "The access annotation of " + type.name + ", which " + bean.name + " extends or implements, does not apply to the resolver method String audit()," +
                " as the annotation is not inherited. Put an access annotation on the class or on the method"

        where:
        bean                      | type
        OfRestrictedInterface     | RestrictedInterface
        OfRestrictedClass         | RestrictedClass
        OfInterfaceOfSuperclass   | RestrictedInterface
    }

    void "an access annotation that restricts nothing, is inherited, or has another in its place starts: #bean.simpleName"() {
        when:
        start(bean, true)

        then:
        noExceptionThrown()

        where:
        bean << [PermittedMethod, InheritedAnnotation, InheritedTypeAnnotation, AnnotatedMethod, AnnotatedBean, ProxiedBean, OverloadedMethod, PermittedMethodOfRestricted,
                 PackagePrivateOfOtherPackage]
    }

    private static void start(Class<?> bean, boolean roles) {
        ApplicationContext.run(["spec.access": bean.simpleName, "spec.access-roles": roles]).close()
    }

    @Retention(RetentionPolicy.RUNTIME)
    @RolesAllowed("ADMIN")
    static @interface AdminOnly {
    }

    static interface RestrictedMethod {
        @RolesAllowed("ADMIN")
        String audit()
    }

    static class RestrictedBase {
        @AdminOnly
        String audit() { null }
    }

    static abstract class GenericBase<T> {
        @DenyAll
        abstract String audit(T of)
    }

    @RolesAllowed("ADMIN")
    static interface RestrictedInterface {
    }

    @AdminOnly
    static class RestrictedClass {
    }

    static class Implementing implements RestrictedInterface {
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "ImplementedMethod")
    static class ImplementedMethod implements RestrictedMethod {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "OverriddenMethod")
    static class OverriddenMethod extends RestrictedBase {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "GenericMethod")
    static class GenericMethod extends GenericBase<String> {
        @Query
        String audit(String of) { null }
    }

    @GraphQLApi
    @Refreshable
    @Requires(property = "spec.access", value = "ProxiedMethod")
    static class ProxiedMethod implements RestrictedMethod {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @RolesAllowed("USER")
    @Requires(property = "spec.access", value = "MethodOfRestrictedBean")
    static class MethodOfRestrictedBean implements RestrictedMethod {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "OfRestrictedInterface")
    static class OfRestrictedInterface implements RestrictedInterface {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "OfRestrictedClass")
    static class OfRestrictedClass extends RestrictedClass {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "OfInterfaceOfSuperclass")
    static class OfInterfaceOfSuperclass extends Implementing {
        @Query
        String audit() { null }
    }

    static interface Permitted {
        @PermitAll
        String audit()
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "PermittedMethod")
    static class PermittedMethod implements Permitted {
        @Query
        String audit() { null }
    }

    static interface SecuredMethod {
        @Secured("ADMIN")
        String audit()
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "WithoutOverride")
    static class WithoutOverride implements SecuredMethod {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "InheritedAnnotation")
    static class InheritedAnnotation implements SecuredMethod, RestrictedInterface {
        @Override
        @Query
        String audit() { null }
    }

    @Secured("ADMIN")
    static class SecuredClass {
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "InheritedTypeAnnotation")
    static class InheritedTypeAnnotation extends SecuredClass {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "AnnotatedMethod")
    static class AnnotatedMethod extends RestrictedClass implements RestrictedMethod {
        @Query
        @RolesAllowed("USER")
        String audit() { null }
    }

    @GraphQLApi
    @RolesAllowed("USER")
    @Requires(property = "spec.access", value = "AnnotatedBean")
    static class AnnotatedBean extends RestrictedClass {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @Refreshable
    @RolesAllowed("USER")
    @Requires(property = "spec.access", value = "ProxiedBean")
    static class ProxiedBean extends RestrictedClass {
        @Query
        String audit() { null }
    }

    static interface OtherMethod {
        @RolesAllowed("ADMIN")
        String audit(Object of)
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "OverloadedMethod")
    static class OverloadedMethod implements OtherMethod {
        @Query
        String audit(String of) { null }

        String audit(Object of) { null }
    }

    /**
     * Overrides nothing: the method of its superclass is private to another package.
     */
    @GraphQLApi
    @Requires(property = "spec.access", value = "PackagePrivateOfOtherPackage")
    static class PackagePrivateOfOtherPackage extends PackagePrivateAudit.Extended {
        @Query
        String audit() { null }
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "OverriddenByWayOfPublic")
    static class OverriddenByWayOfPublic extends PackagePrivateAudit.Opened {
        @Query
        String audit() { null }
    }

    @RolesAllowed("ADMIN")
    static interface PermittedMethodOfRestrictedInterface {
        @PermitAll
        String audit()
    }

    @GraphQLApi
    @Requires(property = "spec.access", value = "PermittedMethodOfRestricted")
    static class PermittedMethodOfRestricted implements PermittedMethodOfRestrictedInterface {
        @Query
        String audit() { null }
    }

    @Singleton
    @Requires(property = "spec.access-roles", value = "true")
    static class NoRolesResolver implements GraphQLRolesResolver {
        @Override
        Collection<String> roles(GraphQLRequest request, graphql.GraphQLContext context) { [] }
    }
}
