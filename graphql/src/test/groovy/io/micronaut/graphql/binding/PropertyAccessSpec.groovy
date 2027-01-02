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

import com.fasterxml.jackson.annotation.JsonAutoDetect
import com.fasterxml.jackson.annotation.JsonCreator
import graphql.schema.DataFetchingEnvironment
import groovy.transform.PackageScope
import io.micronaut.context.annotation.AliasFor
import io.micronaut.core.annotation.AccessorsStyle
import io.micronaut.core.annotation.AnnotationMetadata
import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanConstructor
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.BeanProperty
import io.micronaut.core.type.Argument
import io.micronaut.graphql.MappedCreator
import io.micronaut.graphql.ReplacedCreator
import io.micronaut.graphql.WithPackageScopedGetter
import io.micronaut.graphql.annotation.GraphQLAccessChecked
import io.micronaut.inject.annotation.MutableAnnotationMetadata
import io.micronaut.security.annotation.Secured
import jakarta.annotation.Nonnull
import jakarta.annotation.Nullable
import jakarta.annotation.security.PermitAll
import jakarta.annotation.security.RolesAllowed
import jakarta.json.bind.annotation.JsonbCreator
import org.bson.codecs.pojo.annotations.BsonCreator
import spock.lang.Specification

import java.lang.annotation.Repeatable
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

    void "a method that a companion object inherits from a class whose type argument is missing may be the creator"() {
        given:
        Class<?> type = new MissingClassLoader().loadClass(ByCompanionOfMissing.name)
        Constructor<?> constructor = type.declaredConstructors.find { it.parameterCount == 1 }

        expect:
        !PropertyAccess.describes(described(constructor, ByMethod), constructor, 0)
    }

    void "an access annotation is not taken for that of what is read if the members cannot be reflected: #annotated.simpleName"() {
        given: "a class that names a missing one, and the annotations that an introspection of it has"
        Class<?> type = new MissingClassLoader().loadClass(NamingMissing.name)
        BeanIntrospection<?> metadata = BeanIntrospection.getIntrospection(annotated)
        BeanIntrospection<?> introspection = Stub() {
            getBeanType() >> type
            getAnnotationMetadata() >> metadata.annotationMetadata
            getConstructorArguments() >> Argument.ZERO_ARGUMENTS
        }
        PropertyAccess denied = PropertyAccess.denyAll()

        when:
        type.declaredMethods

        then:
        thrown(NoClassDefFoundError)

        expect:
        PropertyAccess.of(introspection, metadata.getRequiredProperty("label", String), { denied }).is(denied)

        where: "the annotation permits everyone, or restricts the property to others than the type"
        annotated << [IntrospectedGetter, IntrospectedByUsers]
    }

    void "a property is restricted by what GraphQL Java may read it from: #type.simpleName.#property"() {
        expect:
        PropertyAccess.isRestricted(type, property, null)
        !PropertyAccess.isRestricted(type, "label", null)

        where:
        type                 | property
        // a getter may take the environment
        WithEnvironment      | "content"
        // isActive() reads the field isActive, whether as active or by its own name
        WithFieldOfGetter    | "active"
        WithFieldOfGetter    | "isActive"
        // the container of an annotation given twice, also of one on an annotation
        WithRepeated         | "content"
        WithRepeatedMeta     | "content"
        // geteMail() reads eMail
        WithSecondCapital    | "eMail"
        // the name that a property has in Java
        WithDollar           | 'price$usd'
        // Groovy gives the annotation to the field only, and the field another name
        WithLazy             | "content"
        WithTrait            | "content"
        WithTraitOfUnderscores | "content"
        // it takes the first letter after the prefix, or of the method, in lower case
        WithOtherCase        | "content"
        WithOtherCase        | "active"
        WithOtherCase        | "name"
        // the constant of an interface is a field of every class that implements it
        WithRestrictedConstant | "content"
        // the introspection of a type may have other getters
        WithReadPrefix       | "content"
        // it calls a method that returns nothing, too
        WithAction           | "open"
        // it cannot call a static method of the name of the property, and reads the field
        WithStaticAccessor   | "content"
    }

    void "a method that takes another argument, or that a property only starts with the name of, restricts nothing: #property"() {
        expect:
        !PropertyAccess.isRestricted(type, property, null)

        where:
        type             | property
        WithOtherMethods | "content"
        WithOtherMethods | "active"
        WithOtherMethods | "label"
        // isLand is no getter of land
        WithOtherMethods | "island"
        // only Kotlin adds something to the name of a method
        WithDollar       | "price"
    }

    void "an annotation whose value is an array of others that it is not the container of restricts nothing"() {
        expect:
        !PropertyAccess.isRestricted(WithListOfAnnotations, "content", null)
    }

    void "what only looks like a part of a property permits nobody to read it, if the type is restricted: #type.simpleName"() {
        expect:
        PropertyAccess.isRestricted(type, "content", null)
        !PropertyAccess.isRestricted(type, "label", null)

        where:
        type << [LockedWithFieldOfOtherName, LockedWithFieldOfDollar, LockedWithFieldOfGetter, LockedWithOtherGetter,
                 LockedWithHiddenField, LockedWithComponentOfGetter, LockedWithOtherSignature, LockedWithConstant,
                 LockedWithHiddenFieldOnly, LockedWithFieldBesideInheritedGetter, LockedWithFieldThatHidesAnother,
                 LockedWithOverriddenGetter, LockedWithGetterOfProtectedField, LockedWithOtherCase, LockedWithStaticOfInterface,
                 LockedWithPackageScopedGetter, LockedWithPrivateGetter, LockedWithStaticField, LockedWithStaticFieldBesideGetter, LockedWithInheritedPublicField,
                 LockedWithStaticGetter, LockedWithLowerCaseGetter, LockedWithPrivateBooleanGetter, LockedWithReadPrefix, LockedWithPrivateAccessor, LockedWithPrivateGetters,
                 LockedWithOtherGetterOfEnvironment,
                 LockedWithAccessorOfEnvironment, LockedWithBooleanGetterOfInterface, LockedWithOtherBooleanGetter,
                 LockedWithStaticGetterBesideBoolean, LockedWithPrivateGetterBesideBoolean, BridgedGetters.LockedWithHiddenInterface,
                 IntrospectedWithAccessor, IntrospectedWithGetterOfEnvironment, IntrospectedWithStaticGetter,
                 BridgedGetters.LockedWithBridge, BridgedGetters.LockedWithGeneric]
    }

    void "what a property is read from permits everyone to read it, also if the type is restricted: #type.simpleName.#property"() {
        expect:
        !PropertyAccess.isRestricted(type, property, null)
        PropertyAccess.isRestricted(type, "content", null)

        where:
        type                  | property
        LockedWithPermissions | "ofGetter"
        LockedWithPermissions | "ofEnvironment"
        LockedWithPermissions | "ofField"
        LockedWithPermissions | "ofFieldOnly"
        LockedWithPermissions | "ofSuperclass"
        LockedWithPermissions | "ofProtectedFieldOnly"
        LockedWithPermissions | "ofSuperclassBehindInterface"
        LockedWithPermissions | "ofPrivateGetter"
        LockedWithPermissions | "ofStatic"
        LockedWithPermissions | "ofEmpty"
        LockedWithPermissions | "ofPrivateGetterOfSuperclass"
        LockedWithPermissions | "ofStaticGetterOfInterface"
        LockedWithPermissions | "ofOtherName"
        LockedWithPermissions | "ofBoolean"
        LockedWithPermissions | "ofBoxedBoolean"
        LockedWithPermissions | "ofGetterOfInterface"
        LockedWithPermissions | "ofAccessorOfInterface"
        BridgedGetters.LockedWithFieldOfOtherType | "label"
        IntrospectedWithEmptyPrefix | "label"
        IntrospectedRecord | "label"
        IntrospectedWithReadPrefix | "label"
        BridgedGetters.LockedWithHiddenGetter | "label"
        LockedWithGetPrefix | "label"
        LockedWithPermissions | "ofFieldBesidePrivateAccessor"
        LockedWithPermissions | "ofGetterOfEnvironmentBesideField"
        BridgedGetters.HiddenWithAccessor | "label"
        BridgedGetters.HiddenWithGetter | "label"
        BridgedGetters.HiddenWithGetterOfInterface | "label"
        LockedWithPermissions | "ofBooleanGetterOfInterface"
        BridgedGetters.LockedWithBridge | "label"
        BridgedGetters.LockedWithGeneric | "label"
        LockedWithPermissions | "ofAnonymous"
        LockedWithPermissions | "ofActive"
        LockedRecord          | "ofComponent"
        LockedRecord          | "ofAccessor"
    }

    void "a permission that a getter does not inherit lifts no restriction of the class that overrides it: #type.simpleName.#property"() {
        expect:
        PropertyAccess.isRestricted(type, property, null) == restricted

        where:
        type                            | property            | restricted
        LockedWithPermissions           | "ofProtectedGetter" | true
        LockedWithPermissions           | "ofInterface"       | true
        LockedWithPackageScopedGetter   | "motto"             | true
        BridgedGetters.LockedInPackage  | "label"             | true
        LockedWithSuperclassOfInterface | "label"             | true
        LockedOfLockedInterface         | "label"             | true
        // it is that of the restriction, or is inherited
        OfLockedInterface               | "label"             | false
        OfLockedInterface               | "content"           | true
        OfInterfaceBelowLocked          | "label"             | false
        LockedWithInheritedPermission   | "label"             | false
    }

    void "what an introspection may read from a field is permitted by the annotation of the field only, if the type is restricted: #type.simpleName"() {
        expect: "the field is read, rather than the getter beside it"
        BeanIntrospection.getIntrospection(type).getRequiredProperty("content", String).get(type.newInstance()) == "gold"
        PropertyAccess.isRestricted(type, "content", null)
        !PropertyAccess.isRestricted(type, "label", null)

        where:
        type << [IntrospectedFieldBesideGetter, IntrospectedPrivateFieldBesideGetter, IntrospectedInheritedFieldBesideGetter,
                 IntrospectedDetectedFieldBesideGetter, IntrospectedDetectedFieldWithoutMetadata, IntrospectedMarkedFieldBesideGetter,
                 IntrospectedMarkedFieldWithoutMetadata, IntrospectedMarkedAccessorBesideGetter,
                 IntrospectedPrivateFieldWithoutMetadata, IntrospectedFieldByCompiledAnnotation,
                 BridgedGetters.LockedElsewhere]
    }

    void "the getter that an introspection reads a property with permits everyone to read it, whatever its field says: #type.simpleName"() {
        expect:
        BeanIntrospection.getIntrospection(type).getRequiredProperty("label", String).get(type.newInstance()) == "label"
        !PropertyAccess.isRestricted(type, "label", null)
        PropertyAccess.isRestricted(type, "content", null)

        where:
        type << [IntrospectedGetter, IntrospectedGetterByMetaAnnotation, IntrospectedGetterOfPackage, IntrospectedGetterOfMarkedField,
                 IntrospectedBesideStaticGetter, BridgedGetters.LockedRecord]
    }

    void "an access annotation that only an introspection has does not replace that of the type, as it may be of something else"() {
        given: "one that reflection does not find"
        BeanIntrospection<?> introspection = BeanIntrospection.getIntrospection(IntrospectedWithCompiledAnnotation)

        expect:
        PropertyAccess.isRestricted(IntrospectedWithCompiledAnnotation, "label", null)
        PropertyAccess.of(introspection, introspection.getRequiredProperty("label", String), { null }) != null
        PropertyAccess.of(introspection, introspection.getRequiredProperty("content", String), { null }) != null
    }

    void "a property that an introspection reads from something unknown is not permitted to everyone, and has no rule"() {
        given:
        BeanIntrospection<?> introspection = BeanIntrospection.getIntrospection(IntrospectedGetter)

        when:
        IntrospectedProperty read = new IntrospectedProperty(IntrospectedGetter, PropertyAccess.hierarchy(IntrospectedGetter),
                new PropertyAccess.Property(name, [] as Set<String>, introspection, false, [] as Set<AccessRule>), introspection)

        then:
        read.isPermitted() == known
        read.hasRule(new AccessRule(true, false, false, [] as Set), false) == known

        where:
        name      | known
        "label"   | true
        "unknown" | false
    }

    void "an introspection that the annotations of the type do not tell of may read the field of a property: #type.simpleName"() {
        given:
        BeanIntrospection<?> introspection = BeanIntrospection.getIntrospection(type)
        BeanProperty<?, ?> property = introspection.getRequiredProperty("content", String)

        expect: "the rule of the type applies, or nobody may read it"
        property.get(type.getDeclaredConstructor().newInstance()) == "gold"
        PropertyAccess.of(introspection, property, { PropertyAccess.isRestricted(type, "content", null) ? PropertyAccess.denyAll() : null }) != null

        where:
        type << [LibraryField, LibraryStyled, LibraryFluent, LibraryPrefixed, WithoutMetadata]
    }

    void "an introspection of another class may read a property with a getter of an optional, whose setter has another type"() {
        given:
        BeanIntrospection<?> introspection = BeanIntrospection.getIntrospection(LibraryOptional)
        BeanProperty<?, ?> property = introspection.getRequiredProperty("content", String)

        expect:
        PropertyAccess.of(introspection, property, { null }).other != null
    }

    void "a method that an introspection of another class does not read a property with does not change who may read it"() {
        given:
        BeanIntrospection<?> introspection = BeanIntrospection.getIntrospection(LibraryWithOtherMethods)

        when:
        PropertyAccess access = PropertyAccess.of(introspection, introspection.getRequiredProperty("content", String), { PropertyAccess.denyAll() })

        then: "the annotation of the getter takes precedence"
        access.rule == new AccessRule(false, false, false, ["ADMIN"] as Set)
        access.other == null
    }

    void "an introspection that another class makes is looked at, although the type is checked: #type.simpleName"() {
        given:
        MutableAnnotationMetadata metadata = new MutableAnnotationMetadata()
        metadata.addDeclaredAnnotation(GraphQLAccessChecked.name, [:])
        metadata.addDeclaredAnnotation(AccessRule.ROLES_ALLOWED, [value: ["ADMIN"] as String[]])
        MutableAnnotationMetadata ofGetter = new MutableAnnotationMetadata()
        ofGetter.addDeclaredAnnotation(AccessRule.PERMIT_ALL, [:])
        BeanIntrospection<?> introspection = Stub() {
            getBeanType() >> type
            getAnnotationMetadata() >> metadata
            hasDeclaredAnnotation(GraphQLAccessChecked) >> true
            getConstructorArguments() >> Argument.ZERO_ARGUMENTS
        }
        BeanProperty<?, ?> property = Stub() {
            getName() >> "content"
            getAnnotationMetadata() >> ofGetter
        }

        expect:
        PropertyAccess.of(introspection, property, { null }) != null

        where:
        type << [LibraryField, LibraryOfIntrospected]
    }

    void "a restricted method that an introspection of another class may read a property with restricts it, whatever it returns"() {
        expect: "the property has the type of its setter"
        BeanIntrospection.getIntrospection(LibraryPrefixedOptional).getRequiredProperty("content", String) != null
        PropertyAccess.isRestricted(LibraryPrefixedOptional, "content", null)
    }

    void "a type with an annotation whose value permits everyone is not restricted: #type.simpleName"() {
        expect:
        PropertyAccess.isRestricted(type, "content", null) == restricted

        where:
        type                 | restricted
        WithPermittingAlias  | false
        WithRestrictingAlias | true
    }

    void "an introspection that the type itself is annotated for is told from others"() {
        expect:
        IntrospectedProperty.isOfType(BeanIntrospection.getIntrospection(type)) == own

        where:
        type              | own
        IntrospectedGetter | true
        LibraryField      | false
        LibraryStyled     | false
        LibraryFluent     | false
        LibraryPrefixed   | false
    }

    void "a method that no property is read with restricts none: #property"() {
        expect:
        !PropertyAccess.isRestricted(WithMethodsThatReadNothing, property, null)

        where:
        property << ["empty", "land"]
    }

    void "the constant of an interface does not restrict a property that is read with a getter"() {
        expect:
        PropertyAccess.isRestricted(WithRestrictedConstant, "content", null)
        !PropertyAccess.isRestricted(WithGetterBesideConstant, "content", null)
    }

    void "the introspection of a type does not read a property with a method that returns nothing"() {
        given:
        Class<?> withoutIntrospection = new WithIntrospectedAction() {
            @Override
            @AdminOnly
            void open() { }
        }.getClass()

        expect:
        !PropertyAccess.isRestricted(WithIntrospectedAction, "open", null)
        !PropertyAccess.isRestricted(LockedWithIntrospectedAction, "open", null)
        !PropertyAccess.isRestricted(withoutIntrospection, "open",
                BeanIntrospection.getIntrospection(WithIntrospectedAction).getRequiredProperty("open", boolean))
        PropertyAccess.isRestricted(withoutIntrospection, "open", null)
        PropertyAccess.isRestricted(LockedWithAction, "open", null)
        PropertyAccess.isRestricted(LockedWithActionBesideField, "open", null)
    }

    void "the field of another name restricts a property only if Groovy gives it that name: #type.simpleName"() {
        expect:
        !PropertyAccess.isRestricted(type, "content", null)

        where:
        type << [WithFieldOfOtherName, WithFieldOfOtherTrait, WithFieldOfDollar]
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

    static class WithEnvironment {
        String getLabel() { "label" }

        @RolesAllowed("ADMIN")
        String getContent(DataFetchingEnvironment environment) { "gold" }
    }

    static class WithFieldOfGetter {
        @AdminOnly
        private final boolean isActive = true

        String getLabel() { "label" }

        boolean isActive() { isActive }
    }

    static class WithRepeated {
        String getLabel() { "label" }

        @Needs("a")
        @Needs("b")
        String getContent() { "gold" }
    }

    static class WithRepeatedMeta {
        String getLabel() { "label" }

        @NeedsBoth
        String getContent() { "gold" }
    }

    static class WithSecondCapital {
        String getLabel() { "label" }

        @RolesAllowed("ADMIN")
        String geteMail() { "gold" }
    }

    static class WithDollar {
        String getLabel() { "label" }

        @RolesAllowed("ADMIN")
        String 'getPrice$usd'() { "gold" }
    }

    static class WithLazy {
        String label = "label"

        @AdminOnly
        @Lazy
        String content = "gold"
    }

    static class WithTrait implements Contained {
        String label = "label"
    }

    static class WithTraitOfUnderscores implements Contained__Twice {
        String label = "label"
    }

    static class WithOtherCase {
        String label = "label"

        // has no upper case of a single letter
        private String ßX = "label"

        @AdminOnly
        String getcontent() { "gold" }

        @AdminOnly
        boolean isactive() { true }

        @AdminOnly
        String Name() { "gold" }
    }

    static interface RestrictedConstant {
        @AdminOnly
        String content = "gold"
    }

    static class WithRestrictedConstant implements RestrictedConstant {
        String label = "label"
    }

    static interface Readable {
        @AdminOnly
        String readContent()
    }

    @AccessorsStyle(readPrefixes = ["read", ""])
    static class WithReadPrefix implements Readable {
        String label = "label"

        @Override
        String readContent() { "gold" }
    }

    static class WithGetterBesideConstant extends WithRestrictedConstant {
        String getContent() { "label" }
    }

    static class WithAction {
        String label = "label"

        boolean isOpen() { true }

        @AdminOnly
        void open() { }
    }

    @Introspected
    static class WithIntrospectedAction extends WithAction {
    }

    @RolesAllowed("ADMIN")
    static class LockedWithAction {
        @PermitAll
        boolean isOpen() { true }

        void open() { }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithActionBesideField {
        @Everyone
        private boolean open = true

        void open() { }
    }

    @RolesAllowed("ADMIN")
    static interface LockedInterface {
        @PermitAll
        String getLabel()

        String getContent()
    }

    static class OfLockedInterface implements LockedInterface {
        @Override
        String getLabel() { "label" }

        @Override
        String getContent() { "gold" }
    }

    /**
     * The interface permits what it restricts itself, but not what the class does.
     */
    @RolesAllowed("ADMIN")
    static class LockedOfLockedInterface extends OfLockedInterface {
        @Override
        String getLabel() { "label" }
    }

    static interface BelowLocked extends LockedInterface {
        @PermitAll
        String getLabel()
    }

    static class OfInterfaceBelowLocked implements BelowLocked {
        @Override
        String getLabel() { "label" }

        @Override
        String getContent() { "gold" }
    }

    static interface WithInheritedPermission {
        @Secured("isAnonymous()")
        String getLabel()
    }

    @RolesAllowed("ADMIN")
    static class LockedWithInheritedPermission implements WithInheritedPermission {
        @Override
        String getLabel() { "label" }
    }

    static interface WithPermission {
        @PermitAll
        String getLabel()
    }

    static class WithLabelOfSuperclass {
        String getLabel() { "label" }
    }

    static class BelowLabelOfSuperclass extends WithLabelOfSuperclass {
    }

    /**
     * Its superclass has the getter, which is farther away than the interface.
     */
    @RolesAllowed("ADMIN")
    static class LockedWithSuperclassOfInterface extends BelowLabelOfSuperclass implements WithPermission {
    }

    static interface Opening {
        @PermitAll
        boolean isOpen()
    }

    @RolesAllowed("ADMIN")
    static class LockedOpening {
    }

    @Introspected
    static class LockedWithIntrospectedAction extends LockedOpening implements Opening {
        @PermitAll
        @Override
        boolean isOpen() { true }

        void open() { }
    }

    static class WithStaticAccessor {
        String label = "label"

        private static String content = "gold"

        @AdminOnly
        static String content() { content }
    }

    static class WithMethodsThatReadNothing {
        boolean isEmpty() { true }

        @AdminOnly
        static WithMethodsThatReadNothing empty() { new WithMethodsThatReadNothing() }

        String getLand() { "land" }

        @AdminOnly
        String island() { "gold" }
    }

    static class WithFieldOfOtherName {
        @AdminOnly
        private String audit__content = "gold"

        String getContent() { "straw" }
    }

    static class WithFieldOfOtherTrait implements Empty {
        @AdminOnly
        private String io_micronaut_graphql_binding_Contained__content = "gold"

        String getContent() { "straw" }
    }

    static class WithFieldOfDollar {
        private String content = "straw"

        @AdminOnly
        private String $content = "gold"

        String getContent() { content }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithFieldOfOtherName {
        @Everyone
        private String audit__content = "straw"

        @Everyone
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithFieldOfDollar {
        @Everyone
        private String $content = "straw"

        @Everyone
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithFieldOfGetter {
        @Everyone
        private boolean isContent = true

        @Everyone
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithOtherGetter {
        @Everyone
        String getLabel() { "label" }

        @Everyone
        boolean isContent() { true }

        String getContent() { "gold" }
    }

    static class WithHiddenField {
        @Everyone
        private String content = "straw"
    }

    @RolesAllowed("ADMIN")
    static class LockedWithHiddenField extends WithHiddenField {
        @Everyone
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithHiddenFieldOnly extends WithHiddenField {
        @Everyone
        String getLabel() { "label" }
    }

    static class WithContentOfAnyone {
        @Everyone
        protected String content = "straw"
    }

    static class WithGetter {
        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithFieldBesideInheritedGetter extends WithGetter {
        @Everyone
        protected String content = "straw"

        @Everyone
        String getLabel() { "label" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithFieldThatHidesAnother extends WithContentOfAnyone {
        private String content = "gold"

        @Everyone
        String getLabel() { "label" }

        String getContent() { content }
    }

    @RolesAllowed("ADMIN")
    static record LockedWithComponentOfGetter(@Everyone String label, @Everyone boolean isContent) {
        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithOtherSignature {
        @Everyone
        String getLabel() { "label" }

        String getContent() { "gold" }

        @Everyone
        String getContent(DataFetchingEnvironment environment) { "straw" }
    }

    static class WithPermittedField {
        @Everyone
        private String content = "straw"

        String getContent() { content }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithOverriddenGetter extends WithPermittedField {
        @Everyone
        String getLabel() { "label" }

        @Override
        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithGetterOfProtectedField extends WithContentOfAnyone {
        @Everyone
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithOtherCase {
        @Everyone
        String getLabel() { "label" }

        @Everyone
        String getContent() { "straw" }

        String Content() { "gold" }
    }

    static interface WithStaticGetter {
        @Everyone
        static String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithStaticOfInterface implements WithStaticGetter {
        @Everyone
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithStaticFieldBesideGetter {
        @Everyone
        public static final String content = "straw"

        String getContent() { "gold" }

        @Everyone
        String getLabel() { "label" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithPackageScopedGetter extends WithPackageScopedGetter {
        @Everyone
        String getLabel() { "label" }

        @Override
        String getMotto() { super.getMotto() }

        String getContent() { "gold" }
    }

    static class WithPrivateGetter {
        private String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithPrivateGetter extends WithPrivateGetter {
        @Everyone
        private String content = "straw"

        @Everyone
        String getLabel() { "label" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithStaticField extends WithContentOfAnyone {
        private static String content = "gold"

        @Everyone
        String getLabel() { "label" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithStaticGetter {
        @Everyone
        private String content = "straw"

        @Everyone
        String getLabel() { "label" }

        static String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithLowerCaseGetter {
        @Everyone
        private String content = "straw"

        @Everyone
        String getLabel() { "label" }

        String getcontent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithPrivateBooleanGetter {
        private String content = "gold"

        @Everyone
        String getLabel() { "label" }

        @Everyone
        private boolean isContent() { true }
    }

    @RolesAllowed("ADMIN")
    @AccessorsStyle(readPrefixes = "read")
    static class LockedWithReadPrefix {
        private String content = "gold"

        @Everyone
        String getLabel() { "label" }

        @Everyone
        String readContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    @AccessorsStyle(readPrefixes = "is")
    static class LockedWithGetPrefix {
        private boolean label = true

        @Everyone
        boolean isLabel() { label }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithPrivateAccessor {
        private String content = "gold"

        @Everyone
        String getLabel() { "label" }

        @Everyone
        private String content() { "straw" }
    }

    static class WithPrivatePermission {
        @Everyone
        private String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithPrivateGetters extends WithPrivatePermission {
        @Everyone
        String getLabel() { "label" }

        private String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithOtherGetterOfEnvironment {
        @Everyone
        String getLabel() { "label" }

        @Everyone
        String getContent() { "straw" }

        String getContent(DataFetchingEnvironment environment) { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithAccessorOfEnvironment {
        private String content = "gold"

        @Everyone
        String getLabel() { "label" }

        @Everyone
        String content(DataFetchingEnvironment environment) { "straw" }
    }

    static interface WithBooleanGetter {
        @Everyone
        default boolean isContent() { true }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithBooleanGetterOfInterface implements WithBooleanGetter {
        private String content = "gold"

        @Everyone
        String getLabel() { "label" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithOtherBooleanGetter {
        private String content = "gold"

        @Everyone
        String getLabel() { "label" }

        @Everyone
        boolean isContent() { content != null }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithStaticGetterBesideBoolean {
        @Everyone
        String getLabel() { "label" }

        @Everyone
        boolean isContent() { true }

        static String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithPrivateGetterBesideBoolean {
        @Everyone
        String getLabel() { "label" }

        @Everyone
        boolean isContent() { true }

        private String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class IntrospectedWithAccessor {
        public String content = "gold"

        @Everyone
        public String label = "label"

        @Everyone
        String content() { "straw" }
    }

    @RolesAllowed("ADMIN")
    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class IntrospectedWithGetterOfEnvironment {
        public String content = "gold"

        @Everyone
        public String label = "label"

        @Everyone
        String getContent(DataFetchingEnvironment environment) { "straw" }
    }

    @RolesAllowed("ADMIN")
    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class IntrospectedWithStaticGetter {
        public int content = 1

        @Everyone
        public String label = "label"

        @Everyone
        static String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class IntrospectedFieldBesideGetter {
        public String content = "gold"

        @Everyone
        public String label = "label"

        @Everyone
        String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    @Introspected(accessKind = Introspected.AccessKind.FIELD, visibility = Introspected.Visibility.ANY)
    static class IntrospectedPrivateFieldBesideGetter {
        private String content = "gold"

        @Everyone
        private String label = "label"

        @Everyone
        String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class IntrospectedInheritedFieldBesideGetter extends WithPublicField {
        @Everyone
        public String label = "label"

        @Everyone
        String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    @Introspected
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY, getterVisibility = JsonAutoDetect.Visibility.NONE)
    static class IntrospectedDetectedFieldBesideGetter {
        private String content = "gold"

        @Everyone
        private String label = "label"

        @Everyone
        String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    @Introspected(annotationMetadata = false)
    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY, getterVisibility = JsonAutoDetect.Visibility.NONE)
    static class IntrospectedDetectedFieldWithoutMetadata {
        private String content = "gold"

        @Everyone
        private String label = "label"

        @Everyone
        String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    @Introspected(annotationMetadata = false, accessKind = Introspected.AccessKind.FIELD, visibility = Introspected.Visibility.ANY)
    static class IntrospectedPrivateFieldWithoutMetadata {
        private String content = "gold"

        @Everyone
        private String label = "label"

        @Everyone
        String getContent() { "straw" }
    }

    @Retention(RetentionPolicy.CLASS)
    @Introspected(annotationMetadata = false, accessKind = Introspected.AccessKind.FIELD)
    static @interface CompiledModel {
    }

    /**
     * Neither the introspection nor reflection tells how it is read.
     */
    @RolesAllowed("ADMIN")
    @CompiledModel
    static class IntrospectedFieldByCompiledAnnotation {
        public String content = "gold"

        @Everyone
        public String label = "label"

        @Everyone
        String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    @Introspected(annotationMetadata = false)
    static class IntrospectedMarkedFieldWithoutMetadata {
        @Introspected.Property(ignoreOtherAccessors = true)
        public String content = "gold"

        @Everyone
        String getContent() { "straw" }

        @Everyone
        String getLabel() { "label" }
    }

    @RolesAllowed("ADMIN")
    @Introspected
    static class IntrospectedGetterOfMarkedField {
        @Introspected.Property
        private String label = "gold"

        private String content = "gold"

        @Everyone
        String getLabel() { "label" }

        String getContent() { content }
    }

    @RolesAllowed("ADMIN")
    @Introspected
    static class IntrospectedWithCompiledAnnotation {
        @Compiled
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    /**
     * Permits everyone for the compiler only.
     */
    @Retention(RetentionPolicy.CLASS)
    @PermitAll
    static @interface Compiled {
    }

    @RolesAllowed("ADMIN")
    @Introspected(accessKind = [Introspected.AccessKind.METHOD, Introspected.AccessKind.FIELD])
    static class IntrospectedBesideStaticGetter {
        @Everyone
        public String label = "label"

        static String getLabel() { "gold" }

        String getContent() { "gold" }
    }

    @Introspected(classes = BridgedGetters.LockedRecord)
    static class IntrospectsRecordElsewhere {
    }

    @RolesAllowed("ADMIN")
    @Introspected
    static class IntrospectedMarkedFieldBesideGetter {
        @Introspected.Property(ignoreOtherAccessors = true)
        public String content = "gold"

        @Everyone
        String getContent() { "straw" }

        @Everyone
        String getLabel() { "label" }
    }

    @RolesAllowed("ADMIN")
    @Introspected
    static class IntrospectedMarkedAccessorBesideGetter {
        @Introspected.Property(ignoreOtherAccessors = true)
        protected String content() { "gold" }

        @Everyone
        String getContent() { "straw" }

        @Everyone
        String getLabel() { "label" }
    }

    @Introspected(classes = BridgedGetters.LockedElsewhere, accessKind = Introspected.AccessKind.FIELD)
    static class IntrospectsElsewhere {
    }

    @RolesAllowed("ADMIN")
    static class LibraryField {
        public String content = "gold"

        @Everyone
        String getContent() { "straw" }
    }

    @Introspected(accessKind = Introspected.AccessKind.FIELD)
    static class ReadByField {
        public String content = "gold"
    }

    @Introspected(annotationMetadata = false)
    @RolesAllowed("ADMIN")
    static class WithoutMetadata extends ReadByField {
        @Everyone
        String getContent() { "straw" }
    }

    static interface ReadContent {
        @RolesAllowed("ADMIN")
        String readContent()
    }

    static class LibraryStyled implements ReadContent {
        @Override
        String readContent() { "gold" }
    }

    static interface ReadTheContent {
        @RolesAllowed("ADMIN")
        String readTheContent()
    }

    static class LibraryPrefixed implements ReadTheContent {
        @Override
        String readTheContent() { "gold" }
    }

    static interface ReadTheOptional {
        @RolesAllowed("ADMIN")
        Optional<String> readTheContent()
    }

    static class LibraryPrefixedOptional implements ReadTheOptional {
        @Override
        Optional<String> readTheContent() { Optional.of("gold") }

        void setContent(String content) { }
    }

    @RolesAllowed("ADMIN")
    static class LibraryFluent {
        String content() { "gold" }

        @Everyone
        void content(String content) { }

        @Everyone
        String getContent() { "straw" }
    }

    @RolesAllowed("ADMIN")
    static class LibraryOptional {
        Optional<String> readContent() { Optional.of("gold") }

        @RolesAllowed("USER")
        void setContent(String content) { }
    }

    @RolesAllowed("USER")
    static class LibraryWithOtherMethods {
        @RolesAllowed("ADMIN")
        String getContent() { "gold" }

        boolean hasContent() { true }

        private String loadContent() { "straw" }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Secured("isAnonymous()")
    static @interface Ruled {
        @AliasFor(annotation = Secured, member = "value")
        String[] value() default ["isAnonymous()"]
    }

    @Ruled
    static class WithPermittingAlias {
        String getContent() { "gold" }
    }

    @Ruled("ADMIN")
    static class WithRestrictingAlias {
        String getContent() { "gold" }
    }

    @AccessorsStyle(readPrefixes = "read")
    @Introspected(classes = LibraryOptional, ignoreSettersWithDifferingType = false)
    static class LibraryOptionalConfiguration {
    }

    @AccessorsStyle(readPrefixes = "readThe")
    @Introspected(classes = LibraryPrefixedOptional, ignoreSettersWithDifferingType = false)
    static class LibraryPrefixedOptionalConfiguration {
    }

    @AccessorsStyle(readPrefixes = "readThe")
    @Introspected(classes = LibraryPrefixed)
    static class LibraryPrefixedConfiguration {
    }

    @AccessorsStyle(readPrefixes = "", writePrefixes = "")
    @Introspected(classes = LibraryFluent)
    static class LibraryFluentConfiguration {
    }

    @Introspected
    static interface IntrospectedLabel {
        String getLabel()
    }

    /**
     * The annotation of its interface does not tell how another class reads it.
     */
    @RolesAllowed("ADMIN")
    static class LibraryOfIntrospected implements IntrospectedLabel {
        public String content = "gold"

        @Everyone
        String getContent() { "straw" }

        @Override
        String getLabel() { "label" }
    }

    @Introspected(classes = LibraryWithOtherMethods)
    static class LibraryWithOtherMethodsConfiguration {
    }

    @Introspected(classes = LibraryField, accessKind = Introspected.AccessKind.FIELD)
    static class LibraryFieldConfiguration {
    }

    @AccessorsStyle(readPrefixes = "read")
    @Introspected(classes = LibraryStyled)
    static class LibraryStyledConfiguration {
    }

    @RolesAllowed("ADMIN")
    @Introspected
    static class IntrospectedByUsers {
        @RolesAllowed("USER")
        String getLabel() { "label" }
    }

    @RolesAllowed("ADMIN")
    @Introspected
    static class IntrospectedGetter {
        private String text = "label"
        private String label = "gold"

        @Everyone
        String getLabel() { text }

        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    @Model
    static class IntrospectedGetterByMetaAnnotation {
        private String label = "gold"

        @Everyone
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    @Introspected
    static class IntrospectedGetterOfPackage {
        private String label = "gold"

        @Everyone
        @PackageScope
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Introspected
    static @interface Model {
    }

    @RolesAllowed("ADMIN")
    @Introspected
    @AccessorsStyle(readPrefixes = "read")
    static class IntrospectedWithReadPrefix {
        @Everyone
        private String label = "label"

        String readLabel() { label }
    }

    @RolesAllowed("ADMIN")
    @Introspected
    static record IntrospectedRecord(String label) {
        @Everyone
        String label() { label }
    }

    @RolesAllowed("ADMIN")
    @Introspected
    @AccessorsStyle(readPrefixes = "")
    static class IntrospectedWithEmptyPrefix {
        private final String text = "label"

        @Everyone
        String label() { text }
    }

    static class WithPublicField {
        public String content = "gold"
    }

    @RolesAllowed("ADMIN")
    static class LockedWithInheritedPublicField extends WithPublicField {
        @Everyone
        private String content = "straw"

        @Everyone
        String getLabel() { "label" }
    }

    static interface WithConstant {
        @Everyone
        String content = "straw"
    }

    @RolesAllowed("ADMIN")
    static class LockedWithConstant implements WithConstant {
        @Everyone
        String getLabel() { "label" }

        String getContent() { "gold" }
    }

    static class WithPermissions {
        @Everyone
        protected String ofProtectedFieldOnly = "straw"

        @Everyone
        private String ofSuperclass = "straw"

        String getOfSuperclass() { ofSuperclass }

        @Everyone
        private String ofSuperclassBehindInterface = "straw"

        String getOfSuperclassBehindInterface() { ofSuperclassBehindInterface }

        private String getOfPrivateGetterOfSuperclass() { "gold" }

        @Everyone
        protected String getOfProtectedGetter() { "label" }
    }

    static interface Permitted {
        @Everyone
        String getOfInterface()

        String getOfSuperclassBehindInterface()

        static String getOfStaticGetterOfInterface() { "gold" }

        @Everyone
        default boolean isOfBooleanGetterOfInterface() { true }

        @Everyone
        default String getOfGetterOfInterface() { "label" }

        @Everyone
        default String ofAccessorOfInterface() { "label" }
    }


    static abstract class WithInterface extends WithPermissions implements Permitted {
    }

    @RolesAllowed("ADMIN")
    static class LockedWithPermissions extends WithInterface implements Permitted {
        @Everyone
        private String getOfPrivateGetter() { "straw" }

        @Everyone
        static String ofStatic = "straw"

        @Everyone
        boolean isOfEmpty() { true }

        private String ofGetter() { "straw" }

        static LockedWithPermissions ofEmpty() { new LockedWithPermissions() }

        @Everyone
        String getOfPrivateGetterOfSuperclass() { "straw" }

        @Everyone
        String getOfStaticGetterOfInterface() { "straw" }

        @Everyone
        String ofOtherName() { "straw" }

        private boolean ofBoolean = true

        @Everyone
        boolean isOfBoolean() { ofBoolean }

        private Boolean ofBoxedBoolean = true

        @Everyone
        boolean isOfBoxedBoolean() { ofBoxedBoolean }

        @Override
        String getOfProtectedGetter() { super.getOfProtectedGetter() }

        @Everyone
        private String ofFieldBesidePrivateAccessor = "label"

        private String ofFieldBesidePrivateAccessor() { "straw" }

        private String ofGetterOfEnvironmentBesideField = "straw"

        @Everyone
        String getOfGetterOfEnvironmentBesideField(DataFetchingEnvironment environment) { "label" }

        private String ofGetterOfInterface = "straw"

        private String ofAccessorOfInterface = "straw"

        private String getOfOtherName() { "gold" }

        @Everyone
        String ofField = "straw"

        @Everyone
        private String ofFieldOnly = "straw"

        @Everyone
        String getOfGetter() { "straw" }

        @Everyone
        String getOfEnvironment(DataFetchingEnvironment environment) { "straw" }

        @Override
        String getOfInterface() { "straw" }

        @Secured("isAnonymous()")
        String getOfAnonymous() { "straw" }

        @Everyone
        boolean isOfActive() { true }

        String getContent() { "gold" }
    }

    @RolesAllowed("ADMIN")
    static record LockedRecord(@Everyone String ofComponent, String ofAccessor, String content) {
        @Everyone
        String ofAccessor() { ofAccessor }
    }

    /**
     * Unlike the annotation it is annotated with, it may be on a field.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @PermitAll
    static @interface Everyone {
    }

    static class WithOtherMethods {
        @AdminOnly
        private String land

        String getIsland() { "island" }

        @RolesAllowed("ADMIN")
        String getContent(String key) { key }

        @RolesAllowed("ADMIN")
        boolean isActiveToday() { true }

        @RolesAllowed("ADMIN")
        String getLabels() { "labels" }
    }

    static class WithListOfAnnotations {
        @NeedsList([@Needs("a")])
        String getContent() { "straw" }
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

    /**
     * No container that a compiler puts an annotation in.
     */
    @Retention(RetentionPolicy.RUNTIME)
    static @interface NeedsList {
        Needs[] value()
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Needs("a")
    @Needs("b")
    static @interface NeedsBoth {
    }

    static class ByCompanionOfMissing {
        public static final Companion Companion = new Companion()

        ByCompanionOfMissing(String content) {
        }

        static class Companion extends Factory<Missing, ByCompanionOfMissing> {
        }
    }

    static class NamingMissing {
        String getLabel() { "label" }

        Missing getMissing() { null }
    }

    static class Missing {
    }

    /**
     * Loads {@link ByCompanionOfMissing} or {@link NamingMissing} again, without the class {@link Missing}.
     */
    static class MissingClassLoader extends ClassLoader {
        MissingClassLoader() {
            super(PropertyAccessSpec.classLoader)
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) {
            if (name == Missing.name) {
                throw new ClassNotFoundException(name)
            }
            if (!name.startsWith(ByCompanionOfMissing.name) && !name.startsWith(NamingMissing.name)) {
                return super.loadClass(name, resolve)
            }
            Class<?> loaded = findLoadedClass(name)
            if (loaded == null) {
                byte[] bytes = parent.getResourceAsStream(name.replace('.', '/') + ".class").withCloseable { it.bytes }
                loaded = defineClass(name, bytes, 0, bytes.length)
            }
            loaded
        }
    }
}

trait Contained {
    @PropertyAccessSpec.AdminOnly
    String content = "gold"
}

trait Contained__Twice {
    @PropertyAccessSpec.AdminOnly
    String content = "gold"
}

trait Empty {
}
