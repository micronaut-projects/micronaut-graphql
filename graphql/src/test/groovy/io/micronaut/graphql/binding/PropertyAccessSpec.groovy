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
import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanConstructor
import io.micronaut.core.beans.BeanIntrospection
import spock.lang.Specification

import java.lang.annotation.Retention
import java.lang.annotation.RetentionPolicy
import java.lang.reflect.Constructor

class PropertyAccessSpec extends Specification {

    void "an introspection that takes a method for the constructor with the same parameters does not describe it: #type.simpleName"() {
        given: "what such an introspection has: the annotations of the method, and the constructor of the same parameters"
        Constructor<?> constructor = type.getDeclaredConstructor(String)
        BeanConstructor<?> described = Stub() {
            getTargetConstructor() >> constructor
            getAnnotationMetadata() >> BeanIntrospection.getIntrospection(ByMethod).constructor.annotationMetadata
        }

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        !PropertyAccess.describes(described, constructor)

        where:
        type << [ByMethod, ByMethodOrConstructor, ByCompanion, ByInheritedCompanion]
    }

    void "an introspection describes the constructor it creates the type with, and no other: #type.simpleName"() {
        given:
        BeanConstructor<?> described = BeanIntrospection.getIntrospection(type).constructor

        expect:
        PropertyAccess.describes(described, type.getDeclaredConstructor(String))
        !PropertyAccess.describes(described, type.getDeclaredConstructor(Integer))

        where:
        type << [ByConstructor, ByAnnotatedConstructor, ByComposedAnnotation, ByJacksonAnnotation]
    }

    void "a method that is no creator does not hide the constructor with the same parameters: #type.simpleName"() {
        given:
        BeanConstructor<?> described = BeanIntrospection.getIntrospection(type).constructor

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        PropertyAccess.describes(described, type.getDeclaredConstructor(String))

        where:
        type << [WithHelper, WithComposedAnnotationAndHelper, WithJacksonAnnotationAndHelper, WithCompanionHelper]
    }

    void "a constructor is not described by annotations that it does not have, if a method could have them"() {
        given: "a method whose annotation reflection does not show, as that of a class that is missing"
        Constructor<?> constructor = WithHelper.getDeclaredConstructor(String)
        BeanConstructor<?> described = Stub() {
            getTargetConstructor() >> constructor
            getAnnotationMetadata() >> BeanIntrospection.getIntrospection(other).constructor.annotationMetadata
        }

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        !PropertyAccess.describes(described, constructor)

        where:
        other << [ByComposedAnnotation, ByJacksonAnnotation]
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
}
