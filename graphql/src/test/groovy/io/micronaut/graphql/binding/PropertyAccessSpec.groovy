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

import com.fasterxml.jackson.annotation.JsonCreator
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanConstructor
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.graphql.MappedCreator
import io.micronaut.graphql.ReplacedCreator
import jakarta.annotation.Nonnull
import jakarta.annotation.Nullable
import jakarta.annotation.security.RolesAllowed
import jakarta.json.bind.annotation.JsonbCreator
import org.bson.codecs.pojo.annotations.BsonCreator
import spock.lang.Specification

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.reflect.Constructor

class PropertyAccessSpec extends Specification {

    void "an introspection that takes a method for the constructor with the same parameters does not describe it: #type.simpleName, #recorded.simpleName"() {
        given: "what such an introspection has: the annotations of the method, with those of its class if it is static, and the constructor of the same parameters"
        Constructor<?> constructor = type.getDeclaredConstructor(String)
        BeanConstructor<?> described = described(constructor, recorded)

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        !PropertyAccess.describes(described, constructor, 0)

        where:
        [type, recorded] << [
                [ByMethod, ByMethodOrConstructor, ByCompanion, ByInheritedCompanion, ByJsonbMethod, ByBsonCompanion],
                [ByMethod, WithHelper]
        ].combinations()
    }

    void "an introspection describes the constructor it creates the type with, and no other: #type.simpleName"() {
        given:
        BeanConstructor<?> described = BeanIntrospection.getIntrospection(type).constructor

        expect:
        PropertyAccess.describes(described, type.getDeclaredConstructor(String), 0)
        !PropertyAccess.describes(described, type.getDeclaredConstructor(Integer), 0)

        where:
        type << [ByConstructor, ByAnnotatedConstructor, ByComposedAnnotation, ByJacksonAnnotation]
    }

    void "a method that is no creator does not hide the constructor with the same parameters: #type.simpleName"() {
        given:
        BeanConstructor<?> described = BeanIntrospection.getIntrospection(type).constructor

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        PropertyAccess.describes(described, type.getDeclaredConstructor(String), 0)

        where:
        type << [WithHelper, WithComposedAnnotationAndHelper, WithJacksonAnnotationAndHelper, WithCompanionHelper,
                 WithAuditedHelper, WithComposedAnnotationAndAuditedHelper, WithNestedAnnotationAndAuditedHelper]
    }

    void "a method that is no creator does not hide a constructor whose annotation the processor replaces"() {
        given:
        Constructor<?> constructor = WithJsonbAnnotationAndHelper.getDeclaredConstructor(String)
        BeanConstructor<?> described = described(constructor, WithHelper)

        expect:
        PropertyAccess.describes(described, constructor, 0)
    }

    void "a method with an annotation of the introspection that the constructor lacks may be the creator"() {
        given: "an annotation that a processor of an application takes for the one of a creator"
        Constructor<?> constructor = ByAuditedMethod.getDeclaredConstructor(String)
        BeanConstructor<?> described = described(constructor, WithAuditedHelper)

        expect:
        !PropertyAccess.describes(described, constructor, 0)
    }

    void "a constructor is not described by annotations that it does not have, if a method could have them"() {
        given: "a method whose annotation reflection does not show, as that of a class that is missing"
        Constructor<?> constructor = WithHelper.getDeclaredConstructor(String)
        BeanConstructor<?> described = described(constructor, other)

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        !PropertyAccess.describes(described, constructor, 0)

        where:
        other << [ByComposedAnnotation, ByJacksonAnnotation]
    }

    void "a constructor with an annotation of the introspection that no method has is the one described: #type.simpleName"() {
        given: "an annotation that a mapper adds the one of a creator to"
        BeanConstructor<?> described = BeanIntrospection.getIntrospection(type).constructor

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        PropertyAccess.describes(described, type.getDeclaredConstructor(String), 0)

        where:
        type << [WithMappedAnnotationAndHelper, WithMappedAnnotationAndAuditedHelper]
    }

    void "a method is not taken for a constructor with an annotation of its own: #type.simpleName"() {
        given: "what an introspection has of the method"
        Constructor<?> constructor = type.getDeclaredConstructor(String)
        BeanConstructor<?> described = described(constructor, type)

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        !PropertyAccess.describes(described, constructor, 0)

        where:
        type << [ByMappedMethod, ByMappedMethodOrConstructor, ByMethodOfAuditedType, ByReplacedMethod]
    }

    void "an annotation of null safety, which an introspection may have of any Kotlin method, does not show that the constructor is the one described"() {
        given: "a method whose annotation a processor replaces"
        Constructor<?> constructor = ByReplacedMethodOrNonnullConstructor.getDeclaredConstructor(String)
        BeanConstructor<?> described = described(constructor, WithNonnull)

        expect:
        described.annotationMetadata.hasDeclaredAnnotation(Nonnull)
        !PropertyAccess.describes(described, constructor, 0)
    }

    void "a restriction that only the parameter of the constructor has shows that it is the one described"() {
        given: "an annotation that a transformer replaces with the one of a creator"
        BeanConstructor<?> described = BeanIntrospection.getIntrospection(WithReplacedAnnotationAndHelper).constructor

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        PropertyAccess.describes(described, WithReplacedAnnotationAndHelper.getDeclaredConstructor(String), 0)
    }

    void "a restriction that a parameter of a method may have does not show that the constructor is the one described: #type.simpleName"() {
        given: "what an introspection has of the method"
        Constructor<?> constructor = type.getDeclaredConstructor(String)
        BeanConstructor<?> described = described(constructor, type)

        expect:
        AccessRule.ofProperty(described.arguments[0].annotationMetadata, AnnotationMetadata.EMPTY_METADATA).present
        !PropertyAccess.describes(described, constructor, 0)

        where:
        type << [ByMethodWithRestriction, ByMethodWithHiddenRestriction, ByMethodWithOtherRestriction]
    }

    void "a method of other types than the constructor is not taken for it: #type.simpleName"() {
        given: "an annotation that a transformer replaces, and a method whose parameter has another"
        BeanConstructor<?> described = BeanIntrospection.getIntrospection(type).constructor

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        PropertyAccess.describes(described, type.declaredConstructors.find { it.parameterCount == 1 }, 0)

        where:
        type << [WithWiderHelper, WithWiderCompanionHelper, WithGenericCompanionHelper, WithCompanionHelperOfAnyObject,
                 WithInheritedHelper, WithHelperInheritedTwice, WithInheritedHelperOfOtherResult, WithBoxedHelper,
                 WithHelperObject]
    }

    void "a method that a companion object inherits from a generic class may be the creator: #type.simpleName"() {
        given: "what an introspection has of the method, whose type parameters it knows"
        Constructor<?> constructor = type.declaredConstructors.find { it.parameterCount == 1 }
        BeanConstructor<?> described = described(constructor, ByMethod)

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        !PropertyAccess.describes(described, constructor, 0)

        where:
        type << [ByInheritedCompanion, ByInheritedCompanionOfPrimitive, ByInheritedCompanionOfArray, ByCompanionInheritedTwice,
                 ByRawCompanion]
    }

    void "a restriction may be what a processor makes of the annotation of a method's parameter"() {
        given: "the restriction of the constructor, which a transformer could make of another annotation"
        Constructor<?> constructor = ByMethodWithReplacedRestriction.getDeclaredConstructor(String)
        BeanConstructor<?> described = described(constructor, WithReplacedAnnotationAndHelper)

        expect:
        AccessRule.ofProperty(described.arguments[0].annotationMetadata, AnnotationMetadata.EMPTY_METADATA).present
        !PropertyAccess.describes(described, constructor, 0)
    }

    /**
     * What an introspection has that takes the way it creates a type for the constructor.
     */
    private BeanConstructor<?> described(Constructor<?> constructor, Class<?> recorded) {
        BeanConstructor<?> created = BeanIntrospection.getIntrospection(recorded).constructor
        Stub(BeanConstructor) {
            getTargetConstructor() >> constructor
            getAnnotationMetadata() >> created.annotationMetadata
            getArguments() >> created.arguments
        }
    }

    @Introspected
    static class ByMethod {
        ByMethod(String content) {
        }

        @Creator
        static ByMethod of(String label) {
            new ByMethod(label)
        }
    }

    @Introspected
    static class ByMethodOrConstructor {
        @Creator
        ByMethodOrConstructor(String content) {
        }

        @Creator
        static ByMethodOrConstructor of(String label) {
            new ByMethodOrConstructor(label)
        }
    }

    /**
     * What Kotlin makes of a class with a companion object.
     */
    static class ByCompanion {
        public static final Companion Companion = new Companion()

        ByCompanion(String content) {
        }

        static class Companion {
            @Creator
            ByCompanion of(String label) {
                new ByCompanion(label)
            }
        }
    }

    static abstract class Factory<P, T> {
        @Creator
        T of(P label) {
            null
        }
    }

    static class ByInheritedCompanion {
        public static final Companion Companion = new Companion()

        ByInheritedCompanion(String content) {
        }

        static class Companion extends Factory<String, ByInheritedCompanion> {
        }
    }

    @Introspected
    static class ByConstructor {
        ByConstructor(String content) {
        }

        ByConstructor(Integer number) {
        }
    }

    @Introspected
    static class ByAnnotatedConstructor {
        ByAnnotatedConstructor(Integer number) {
        }

        @Creator
        ByAnnotatedConstructor(String content) {
        }
    }

    /**
     * A creator annotation of an application.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @Creator
    static @interface Maker {
    }

    @Introspected
    static class ByComposedAnnotation {
        ByComposedAnnotation(Integer number) {
        }

        @Maker
        ByComposedAnnotation(String content) {
        }

        static ByComposedAnnotation of(Integer number) {
            new ByComposedAnnotation(number)
        }

        static String describe(String content) {
            content
        }
    }

    @Introspected
    static class ByJacksonAnnotation {
        ByJacksonAnnotation(Integer number) {
        }

        @JsonCreator
        ByJacksonAnnotation(String content) {
        }
    }

    /**
     * An annotation that has nothing to do with creators.
     */
    @Retention(RetentionPolicy.RUNTIME)
    static @interface Audit {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Maker
    static @interface Workshop {
    }

    static class ByJsonbMethod {
        @Creator
        ByJsonbMethod(String content) {
        }

        @JsonbCreator
        static ByJsonbMethod of(String label) {
            new ByJsonbMethod(label)
        }
    }

    static class ByBsonCompanion {
        public static final Companion Companion = new Companion()

        @Creator
        ByBsonCompanion(String content) {
        }

        static class Companion {
            @BsonCreator
            ByBsonCompanion of(String label) {
                new ByBsonCompanion(label)
            }
        }
    }

    static class ByAuditedMethod {
        @Creator
        ByAuditedMethod(String content) {
        }

        @Audit
        static ByAuditedMethod of(String label) {
            new ByAuditedMethod(label)
        }
    }

    @Introspected
    static class WithAuditedHelper {
        @Creator
        @Audit
        WithAuditedHelper(String content) {
        }

        @Audit
        static WithAuditedHelper of(String label) {
            new WithAuditedHelper(label)
        }
    }

    @Introspected
    static class WithComposedAnnotationAndAuditedHelper {
        @Maker
        @Audit
        WithComposedAnnotationAndAuditedHelper(String content) {
        }

        @Audit
        static WithComposedAnnotationAndAuditedHelper of(String label) {
            new WithComposedAnnotationAndAuditedHelper(label)
        }
    }

    @Introspected
    static class WithNestedAnnotationAndAuditedHelper {
        @Workshop
        @Audit
        WithNestedAnnotationAndAuditedHelper(String content) {
        }

        @Audit
        static WithNestedAnnotationAndAuditedHelper of(String label) {
            new WithNestedAnnotationAndAuditedHelper(label)
        }
    }

    static class WithJsonbAnnotationAndHelper {
        @JsonbCreator
        WithJsonbAnnotationAndHelper(String content) {
        }

        static WithJsonbAnnotationAndHelper of(String label) {
            new WithJsonbAnnotationAndHelper(label)
        }
    }

    @Introspected
    static class WithHelper {
        @Creator
        WithHelper(String content) {
        }

        static WithHelper of(String label) {
            new WithHelper(label)
        }
    }

    @Introspected
    static class WithComposedAnnotationAndHelper {
        @Maker
        @Deprecated
        WithComposedAnnotationAndHelper(String content) {
        }

        @Deprecated
        static WithComposedAnnotationAndHelper of(String label) {
            new WithComposedAnnotationAndHelper(label)
        }
    }

    @Introspected
    static class WithJacksonAnnotationAndHelper {
        @JsonCreator
        WithJacksonAnnotationAndHelper(String content) {
        }

        static WithJacksonAnnotationAndHelper of(String label) {
            new WithJacksonAnnotationAndHelper(label)
        }
    }

    @Introspected
    static class WithCompanionHelper {
        public static final Companion Companion = new Companion()

        @Creator
        WithCompanionHelper(String content) {
        }

        static class Companion {
            WithCompanionHelper of(String label) {
                new WithCompanionHelper(label)
            }
        }
    }

    @Introspected
    static class WithMappedAnnotationAndHelper {
        @MappedCreator
        WithMappedAnnotationAndHelper(String content) {
        }

        static WithMappedAnnotationAndHelper of(String label) {
            new WithMappedAnnotationAndHelper(label)
        }
    }

    @Introspected
    static class WithMappedAnnotationAndAuditedHelper {
        @MappedCreator
        @Audit
        WithMappedAnnotationAndAuditedHelper(String content) {
        }

        @Audit
        static WithMappedAnnotationAndAuditedHelper of(String label) {
            new WithMappedAnnotationAndAuditedHelper(label)
        }
    }

    @Introspected
    static class ByMappedMethod {
        @Audit
        ByMappedMethod(String content) {
        }

        @MappedCreator
        static ByMappedMethod of(String label) {
            new ByMappedMethod(label)
        }
    }

    @Introspected
    static class ByMappedMethodOrConstructor {
        @MappedCreator
        ByMappedMethodOrConstructor(String content) {
        }

        @MappedCreator
        static ByMappedMethodOrConstructor of(String label) {
            new ByMappedMethodOrConstructor(label)
        }
    }

    /**
     * An introspection has the annotations of the type for a static method, too.
     */
    @Introspected
    @Audit
    static class ByMethodOfAuditedType {
        @Audit
        ByMethodOfAuditedType(String content) {
        }

        @ReplacedCreator
        static ByMethodOfAuditedType of(String label) {
            new ByMethodOfAuditedType(label)
        }
    }

    @Introspected
    static class ByReplacedMethod {
        @Audit
        ByReplacedMethod(String content) {
        }

        @ReplacedCreator
        static ByReplacedMethod of(String label) {
            new ByReplacedMethod(label)
        }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @RolesAllowed("ADMIN")
    static @interface AdminOnly {
    }

    /**
     * An access annotation that reflection does not show, but that an introspection has.
     */
    @Retention(RetentionPolicy.CLASS)
    @RolesAllowed("ADMIN")
    static @interface HiddenAdminOnly {
    }

    @Retention(RetentionPolicy.RUNTIME)
    @RolesAllowed("OWNER")
    static @interface OwnerOnly {
    }

    @Introspected
    static class WithReplacedAnnotationAndHelper {
        @ReplacedCreator
        WithReplacedAnnotationAndHelper(@AdminOnly String content) {
        }

        static WithReplacedAnnotationAndHelper of(@Nullable String label) {
            new WithReplacedAnnotationAndHelper(label)
        }
    }

    @Introspected
    static class ByMethodWithRestriction {
        ByMethodWithRestriction(@AdminOnly String content) {
        }

        @ReplacedCreator
        static ByMethodWithRestriction of(@AdminOnly String label) {
            new ByMethodWithRestriction(label)
        }
    }

    @Introspected
    static class ByMethodWithHiddenRestriction {
        ByMethodWithHiddenRestriction(@AdminOnly String content) {
        }

        @ReplacedCreator
        static ByMethodWithHiddenRestriction of(@HiddenAdminOnly String label) {
            new ByMethodWithHiddenRestriction(label)
        }
    }

    @Introspected
    static class ByMethodWithOtherRestriction {
        ByMethodWithOtherRestriction(@AdminOnly String content) {
        }

        @ReplacedCreator
        static ByMethodWithOtherRestriction of(@OwnerOnly String label) {
            new ByMethodWithOtherRestriction(label)
        }
    }

    static class ByMethodWithReplacedRestriction {
        ByMethodWithReplacedRestriction(@AdminOnly String content) {
        }

        @ReplacedCreator
        static ByMethodWithReplacedRestriction of(@Audit String label) {
            new ByMethodWithReplacedRestriction(label)
        }
    }

    @Introspected
    static class WithNonnull {
        @Creator
        @Nonnull
        WithNonnull(String content) {
        }
    }

    static class ByReplacedMethodOrNonnullConstructor {
        @Nonnull
        ByReplacedMethodOrNonnullConstructor(String content) {
        }

        @ReplacedCreator
        static ByReplacedMethodOrNonnullConstructor of(String label) {
            new ByReplacedMethodOrNonnullConstructor(label)
        }
    }

    @Introspected
    static class WithWiderHelper {
        @ReplacedCreator
        WithWiderHelper(@AdminOnly Integer content) {
        }

        static WithWiderHelper of(@Audit Number label) {
            new WithWiderHelper(label.intValue())
        }
    }

    @Introspected
    static class WithWiderCompanionHelper {
        public static final Companion Companion = new Companion()

        @ReplacedCreator
        WithWiderCompanionHelper(@AdminOnly Integer content) {
        }

        static class Companion {
            WithWiderCompanionHelper of(@Audit Number label) {
                new WithWiderCompanionHelper(label.intValue())
            }
        }
    }

    /**
     * An introspection has the bound of a type parameter of the method.
     */
    @Introspected
    static class WithGenericCompanionHelper {
        public static final Companion Companion = new Companion()

        @ReplacedCreator
        WithGenericCompanionHelper(@AdminOnly Integer content) {
        }

        static class Companion {
            def <N extends Number> WithGenericCompanionHelper of(@Audit N label) {
                new WithGenericCompanionHelper(label.intValue())
            }
        }
    }

    @Introspected
    static class WithCompanionHelperOfAnyObject {
        public static final Companion Companion = new Companion()

        @ReplacedCreator
        WithCompanionHelperOfAnyObject(@AdminOnly Integer content) {
        }

        static class Companion {
            Object of(@Audit Integer label) {
                label
            }
        }
    }

    static class ByInheritedCompanionOfPrimitive {
        public static final Companion Companion = new Companion()

        ByInheritedCompanionOfPrimitive(int content) {
        }

        static class Companion extends Factory<Integer, ByInheritedCompanionOfPrimitive> {
        }
    }

    static abstract class ArrayFactory<P, T> {
        @Creator
        T of(P[] labels) {
            null
        }
    }

    static class ByInheritedCompanionOfArray {
        public static final Companion Companion = new Companion()

        ByInheritedCompanionOfArray(String[] content) {
        }

        static class Companion extends ArrayFactory<String, ByInheritedCompanionOfArray> {
        }
    }

    static abstract class Helper<P extends Number, T> {
        T of(@Audit P label) {
            null
        }
    }

    static abstract class MiddleHelper<Q extends Number, R> extends Helper<Q, R> {
    }

    @Introspected
    static class WithInheritedHelper {
        public static final Companion Companion = new Companion()

        @ReplacedCreator
        WithInheritedHelper(@AdminOnly Integer content) {
        }

        static class Companion extends Helper<Double, WithInheritedHelper> {
        }
    }

    @Introspected
    static class WithHelperInheritedTwice {
        public static final Companion Companion = new Companion()

        @ReplacedCreator
        WithHelperInheritedTwice(@AdminOnly Integer content) {
        }

        static class Companion extends MiddleHelper<Double, WithHelperInheritedTwice> {
        }
    }

    @Introspected
    static class WithInheritedHelperOfOtherResult {
        public static final Companion Companion = new Companion()

        @ReplacedCreator
        WithInheritedHelperOfOtherResult(@AdminOnly Integer content) {
        }

        static class Companion extends Helper<Integer, String> {
        }
    }

    @Introspected
    static class WithBoxedHelper {
        @ReplacedCreator
        WithBoxedHelper(@AdminOnly int content) {
        }

        static WithBoxedHelper of(@Audit Integer label) {
            new WithBoxedHelper(label)
        }
    }

    static abstract class MiddleFactory<Q, R> extends Factory<Q, R> {
    }

    static class ByCompanionInheritedTwice {
        public static final Companion Companion = new Companion()

        ByCompanionInheritedTwice(String content) {
        }

        static class Companion extends MiddleFactory<String, ByCompanionInheritedTwice> {
        }
    }

    /**
     * What the type parameters stand for is not known.
     */
    static class ByRawCompanion {
        public static final Companion Companion = new Companion()

        ByRawCompanion(String content) {
        }

        static class Companion extends Factory {
        }
    }

    /**
     * An object in a field that is not one that Kotlin makes for a companion object.
     */
    @Introspected
    static class WithHelperObject {
        public static final Maker HELPER = new Maker()

        @ReplacedCreator
        WithHelperObject(@AdminOnly Integer content) {
        }

        static class Maker {
            WithHelperObject of(@Audit Integer label) {
                new WithHelperObject(label)
            }
        }
    }
}
