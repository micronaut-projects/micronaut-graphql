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

import graphql.schema.DataFetchingEnvironment
import io.micronaut.context.annotation.AliasFor
import io.micronaut.context.annotation.Aliases
import io.micronaut.graphql.security.GraphQLRolesResolver
import io.micronaut.security.annotation.Secured
import jakarta.annotation.security.PermitAll
import jakarta.annotation.security.RolesAllowed
import org.graalvm.nativeimage.hosted.Feature
import spock.lang.Specification

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.invoke.MethodHandles
import java.lang.reflect.Proxy
import java.util.function.BiConsumer

class AccessAnnotationsFeatureSpec extends Specification {

    void "a native image keeps the members of a type with an access annotation: #type.simpleName, #expected"() {
        expect:
        new AccessAnnotationsFeature().hasAccessAnnotation(type) == expected

        where:
        type                 | expected
        OnType               | true
        OnGetter             | true
        OnInterface          | true
        OnField              | true
        OnParameter          | true
        OnComponent          | true
        Permitted            | true
        ByMetaAnnotation     | true
        OnEnvironmentGetter  | true
        Repeated             | true
        ByAlias              | true
        ByAliases            | true
        ByAliasOfName        | true
        ByOtherAlias         | false
        // whose properties have their fields in the class itself
        OnCompanion          | true
        OfCompanion          | false
        // which inherits what the property has, as the class itself has nothing of it
        OfInheritingCompanion            | true
        OfCompanionOfInterface           | true
        OfCompanionOfRestrictedInterface | true
        OfCompanionWithoutRestriction    | false
        // its supertypes are looked at for themselves
        Inheriting           | false
        OnMethodWithArgument | false
        ByOtherAnnotation    | false
        Plain                | false
        String               | false
        int                  | false
        OnType[]             | false
    }

    void "a native image keeps the members of every type of a hierarchy with an access annotation: #type.simpleName"() {
        expect: "a type without one may override what another permits everyone to read"
        new AccessAnnotationsFeature().typesToKeep(type) as Set == expected as Set

        where:
        type          | expected
        Inheriting    | [Inheriting, OnType, OnInterface, GroovyObject]
        OfPlain       | [OfPlain, Plain, GroovyObject]
        Plain         | []
        String        | []
        OnInterface[] | []
    }

    void "a native image keeps the members of the access annotations of a type, which are compared"() {
        expect:
        AccessAnnotationsFeature.accessAnnotations(type) as Set == expected as Set

        where:
        type         | expected
        OnField      | [OnlyAdmins, RolesAllowed]
        OnParameter  | [OnlyAdmins, RolesAllowed]
        OnComponent  | [OnlyAdmins, RolesAllowed]
        ByMetaAnnotation | [OnlyManagers, OnlyAdmins, RolesAllowed]
        ByAlias      | [Roles]
        Plain        | []
    }

    void "neither a proxy nor a hidden class, such as that of a lambda, has an access annotation or a class file"() {
        given:
        Object proxy = Proxy.newProxyInstance(OnInterface.classLoader, [OnInterface] as Class<?>[], { self, method, arguments -> null })
        Class<?> hidden = MethodHandles.privateLookupIn(GraphQLRolesResolver, MethodHandles.lookup())
                .defineHiddenClass(classFile(GraphQLRolesResolver), false).lookupClass()

        expect:
        !new AccessAnnotationsFeature().hasAccessAnnotation(proxy.getClass())
        hidden.hidden
        !new AccessAnnotationsFeature().hasAccessAnnotation(hidden)
    }

    void "the members of a type are kept if its class file #description, as nothing tells whether it has an access annotation"() {
        given:
        Class<?> type = new ClassFileLoader(found).define(Plain)

        expect:
        new AccessAnnotationsFeature().hasAccessAnnotation(type)

        where:
        description  | found
        "is missing" | null
        "is invalid" | [1, 2, 3] as byte[]
    }

    void "the members of a type are kept if its annotation is #description: #expected"() {
        given:
        Class<?> type = new AnnotationLoader(loaded).define(ByOtherAnnotation)

        expect:
        new AccessAnnotationsFeature().hasAccessAnnotation(type) == expected

        where:
        description                       | loaded | expected
        "there, though not its class file" | true   | true
        "missing, as the JVM leaves it out" | false  | false
    }

    void "every type that the image can reach is looked at"() {
        given:
        Feature.BeforeAnalysisAccess access = Mock()

        when:
        new AccessAnnotationsFeature().beforeAnalysis(access)

        then:
        1 * access.registerSubtypeReachabilityHandler(_ as BiConsumer, Object)
    }

    static byte[] classFile(Class<?> type) {
        type.classLoader.getResourceAsStream(type.name.replace('.', '/') + ".class").withCloseable { it.bytes }
    }

    /**
     * Gives another class file than that of the class it defines, or none.
     */
    static class ClassFileLoader extends ClassLoader {
        private final byte[] found

        ClassFileLoader(byte[] found) {
            super(AccessAnnotationsFeatureSpec.classLoader)
            this.found = found
        }

        Class<?> define(Class<?> type) {
            byte[] bytes = classFile(type)
            defineClass(type.name, bytes, 0, bytes.length)
        }

        @Override
        InputStream getResourceAsStream(String name) {
            found == null ? null : new ByteArrayInputStream(found)
        }
    }

    /**
     * Has no class file of the annotation {@link Circular}, nor its class if it is not to be loaded.
     */
    static class AnnotationLoader extends ClassLoader {
        private final boolean loaded

        AnnotationLoader(boolean loaded) {
            super(AccessAnnotationsFeatureSpec.classLoader)
            this.loaded = loaded
        }

        Class<?> define(Class<?> type) {
            byte[] bytes = classFile(type)
            defineClass(type.name, bytes, 0, bytes.length)
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) {
            if (name != Circular.name) {
                return super.loadClass(name, resolve)
            }
            if (!loaded) {
                throw new ClassNotFoundException(name)
            }
            findLoadedClass(name) ?: define(Circular)
        }

        @Override
        InputStream getResourceAsStream(String name) {
            name == Circular.name.replace('.', '/') + ".class" ? null : super.getResourceAsStream(name)
        }
    }

    @RolesAllowed("ADMIN")
    static class OnType {
    }

    static class OnGetter {
        @Secured("ADMIN")
        String getContent() { "gold" }
    }

    static interface OnInterface {
        @RolesAllowed("ADMIN")
        String getContent()
    }

    static class OnField {
        @OnlyAdmins
        private String content
    }

    static class OnParameter {
        OnParameter(String label, @OnlyAdmins String content) {
        }
    }

    static record OnComponent(String label, @OnlyAdmins String content) {
    }

    static class Permitted {
        @PermitAll
        String getContent() { "straw" }
    }

    static class OnCompanion {
        static final Companion Companion = new Companion()

        static class Companion {
            @RolesAllowed("ADMIN")
            String getContent() { "gold" }
        }
    }

    static class OfInheritingCompanion {
        static final Companion Companion = new Companion()

        static class Companion extends Inheriting {
        }
    }

    static class OfCompanionOfInterface {
        static final Companion Companion = new Companion()

        static class Companion implements OnInterface {
            @Override
            String getContent() { "gold" }
        }
    }

    static class OfCompanionOfRestrictedInterface {
        static final Companion Companion = new Companion()

        static class Companion implements OnProperty {
        }
    }

    static class OfCompanionWithoutRestriction extends Plain {
        static final Companion Companion = new Companion()

        static class Companion extends Plain {
        }
    }

    /**
     * Has the annotation where Kotlin puts that of a property of an interface.
     */
    static interface OnProperty {
        static class DefaultImpls {
            @RolesAllowed("ADMIN")
            static void getContent$annotations() {
            }
        }
    }

    static class OfCompanion {
        static final Companion Companion = new Companion()

        static class Companion {
            String getContent() { "straw" }
        }
    }

    @OnlyManagers
    static class ByMetaAnnotation {
    }

    static class OnEnvironmentGetter {
        @RolesAllowed("ADMIN")
        String getContent(DataFetchingEnvironment environment) { "gold" }
    }

    static class Repeated {
        @PropertyAccessSpec.Needs("a")
        @PropertyAccessSpec.Needs("b")
        String getContent() { "gold" }
    }

    static class ByAlias {
        @Roles("ADMIN")
        String getContent() { "gold" }
    }

    static class ByAliases {
        @NamedRoles("ADMIN")
        String getContent() { "gold" }
    }

    static class ByAliasOfName {
        @RolesByName("ADMIN")
        String getContent() { "gold" }
    }

    static class ByOtherAlias {
        @Renamed("a")
        String getContent() { "straw" }
    }

    static class Inheriting extends OnType implements OnInterface {
        @Override
        String getContent() { "gold" }
    }

    static class OfPlain extends Plain {
        @PermitAll
        String getLabel() { "label" }
    }

    static class OnMethodWithArgument {
        @RolesAllowed("ADMIN")
        String content(String label) { label }
    }

    @Circular
    static class ByOtherAnnotation {
        @Circular
        String getContent() { "straw" }
    }

    static class Plain {
        String content
    }

    @Retention(RetentionPolicy.RUNTIME)
    @RolesAllowed("ADMIN")
    static @interface OnlyAdmins {
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface Roles {
        @AliasFor(annotation = RolesAllowed, member = "value")
        String[] value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface NamedRoles {
        @Aliases([@AliasFor(annotation = Renamed, member = "value"), @AliasFor(annotation = RolesAllowed, member = "value")])
        String value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface RolesByName {
        @AliasFor(annotationName = "jakarta.annotation.security.RolesAllowed", member = "value")
        String[] value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    static @interface Renamed {
        @AliasFor(member = "name")
        String value() default ""

        String name() default ""
    }

    @Retention(RetentionPolicy.RUNTIME)
    @OnlyAdmins
    static @interface OnlyManagers {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Circular
    static @interface Circular {
    }
}
