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
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.element.VariableElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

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
        return metadata(nativeType) != null;
    }

    private static @Nullable AnnotationMirror metadata(Object nativeType) {
        if (nativeType instanceof JavaNativeElement element) {
            for (AnnotationMirror annotation : element.element().getAnnotationMirrors()) {
                if (annotation.getAnnotationType().asElement() instanceof TypeElement type
                        && type.getQualifiedName().contentEquals(KOTLIN_METADATA)) {
                    return annotation;
                }
            }
        }
        return null;
    }

    /**
     * Whether a stub may leave out what implements a method. Kotlin gives a method with a value class
     * in its signature a mangled name, such as {@code find-MjP1sdY}, which a stub cannot have, but
     * its metadata has. Such a method implements one that has a type variable in the place of the
     * value class.
     *
     * @param declared the native type of a method
     * @param types    the native types of the classes that may implement it
     * @return whether one of them has a method with a mangled name that may implement it
     */
    static boolean isMangledFor(Object declared, Stream<Object> types) {
        if (!(declared instanceof JavaNativeElement method && method.element() instanceof ExecutableElement executable)
                || Stream.concat(Stream.of(executable.getReturnType()), executable.getParameters().stream().map(VariableElement::asType))
                .noneMatch(KaptStubs::isVariable)) {
            return false;
        }
        String mangled = executable.getSimpleName() + "-";
        return types.map(KaptStubs::metadata).filter(Objects::nonNull)
                .flatMap(metadata -> metadata.getElementValues().entrySet().stream())
                .filter(member -> member.getKey().getSimpleName().contentEquals("d2") && member.getValue().getValue() instanceof List<?>)
                .flatMap(member -> ((List<?>) member.getValue().getValue()).stream())
                .anyMatch(name -> name instanceof AnnotationValue value && value.getValue().toString().startsWith(mangled));
    }

    /**
     * @return whether the type is a type variable, or what a {@code suspend} function that returns one takes
     */
    private static boolean isVariable(TypeMirror type) {
        return type.getKind() == TypeKind.TYPEVAR
                || type instanceof DeclaredType declared && declared.asElement() instanceof TypeElement element
                && element.getQualifiedName().contentEquals("kotlin.coroutines.Continuation")
                && declared.getTypeArguments().stream().anyMatch(argument -> argument instanceof WildcardType wildcard
                && wildcard.getSuperBound() != null && wildcard.getSuperBound().getKind() == TypeKind.TYPEVAR);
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
