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

import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.beans.BeanConstructor
import io.micronaut.core.beans.BeanIntrospection
import spock.lang.Specification

import java.lang.reflect.Constructor

class PropertyAccessSpec extends Specification {

    void "an introspection of an earlier Micronaut that takes a static creator for a constructor does not describe it"() {
        given: "what such an introspection has: the annotations of the static method, and the constructor of the same parameters"
        Constructor<?> constructor = ByMethod.getDeclaredConstructor(String)
        BeanConstructor<?> described = Stub() {
            getTargetConstructor() >> constructor
            getAnnotationMetadata() >> BeanIntrospection.getIntrospection(ByMethod).constructor.annotationMetadata
        }

        expect:
        described.annotationMetadata.hasStereotype(Creator)
        !PropertyAccess.describes(described, constructor)
    }

    void "an introspection describes the constructor it creates the type with, and no other: #type.simpleName"() {
        given:
        BeanConstructor<?> described = BeanIntrospection.getIntrospection(type).constructor

        expect:
        PropertyAccess.describes(described, type.getDeclaredConstructor(String))
        !PropertyAccess.describes(described, type.getDeclaredConstructor(Integer))

        where:
        type << [ByConstructor, ByAnnotatedConstructor]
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
}
