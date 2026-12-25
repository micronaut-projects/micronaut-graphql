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
package io.micronaut.graphql.processor;

import io.micronaut.annotation.processing.visitor.JavaNativeElement;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.TypeElement;

/**
 * Recognizes a Kotlin class in the stubs that kapt compiles with javac. Micronaut keeps no
 * {@code kotlin.Metadata} annotation in its annotation metadata, but the stub's own element has it.
 * Loaded only when the processor runs in javac, which puts Micronaut's Java visitor on the path.
 *
 * @since 6.0.0
 */
final class KaptStubs {

    private static final String KOTLIN_METADATA = "kotlin.Metadata";

    private KaptStubs() {
    }

    /**
     * @param nativeType the native type of a class element
     * @return whether it is the stub of a Kotlin class
     */
    static boolean isKotlin(Object nativeType) {
        if (nativeType instanceof JavaNativeElement element) {
            for (AnnotationMirror annotation : element.element().getAnnotationMirrors()) {
                if (annotation.getAnnotationType().asElement() instanceof TypeElement type
                        && type.getQualifiedName().contentEquals(KOTLIN_METADATA)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * @param nativeType the native type of a method of a stub
     * @return whether Kotlin marks the method as an override
     */
    static boolean isOverride(Object nativeType) {
        return nativeType instanceof JavaNativeElement element && element.element().getAnnotation(Override.class) != null;
    }
}
