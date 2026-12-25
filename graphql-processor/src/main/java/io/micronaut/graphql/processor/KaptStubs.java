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
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import java.util.List;
import java.util.Set;

/**
 * Recognizes a Kotlin class in the stubs that kapt compiles with javac. Micronaut keeps no
 * {@code kotlin.Metadata} annotation in its annotation metadata, but the stub's own element has it.
 * Loaded only when the processor runs in javac, which puts Micronaut's Java visitor on the path.
 *
 * @since 6.0.0
 */
final class KaptStubs {

    private static final String KOTLIN_METADATA = "kotlin.Metadata";

    private static final Set<String> BOXES = Set.of("java.lang.Boolean", "java.lang.Byte", "java.lang.Character", "java.lang.Double",
            "java.lang.Float", "java.lang.Integer", "java.lang.Long", "java.lang.Short");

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

    /**
     * Whether a method that javac matches to a declared one may not be what Kotlin implements that
     * with. A stub has {@code Integer} for both {@code Int} and {@code Int?} as a type argument:
     * javac matches {@code f(Int?)} to {@code f(T)}, but for {@code Int} Kotlin means {@code f(Int)}.
     *
     * @param nativeType the native type of a method
     * @param declared   the native type of the method that it overrides in javac
     * @return whether a parameter of a type variable is boxed
     */
    static boolean isBoxed(Object nativeType, Object declared) {
        if (nativeType instanceof JavaNativeElement method && method.element() instanceof ExecutableElement executable
                && declared instanceof JavaNativeElement other && other.element() instanceof ExecutableElement overridden) {
            List<? extends VariableElement> parameters = executable.getParameters();
            for (int i = 0; i < parameters.size(); i++) {
                if (overridden.getParameters().get(i).asType().getKind() == TypeKind.TYPEVAR
                        && parameters.get(i).asType() instanceof DeclaredType type
                        && type.asElement() instanceof TypeElement element && BOXES.contains(element.getQualifiedName().toString())) {
                    return true;
                }
            }
        }
        return false;
    }
}
