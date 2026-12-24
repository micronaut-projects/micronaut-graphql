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
import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.VisitorContext;

import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.util.Types;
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
     * Kotlin writes {@code List<? extends T>} for a parameter of an interface, and
     * {@code List<String>} for that of a class that gives {@code T} a final type, so javac takes
     * the latter method for no override. This finds what it implements: a method that Kotlin marks
     * as an override has the erasure of no other method of the interfaces of its class.
     *
     * @param method  a method
     * @param context the context of the Java visitor
     * @return the methods of interfaces that a method of a stub of kapt implements, and that javac
     * does not tell of
     */
    static Stream<MethodElement> implemented(MethodElement method, VisitorContext context) {
        ClassElement type = method.getDeclaringType();
        if (!(method.getNativeType() instanceof JavaNativeElement stub) || !(stub.element() instanceof ExecutableElement own)
                || own.getAnnotation(Override.class) == null || !isKotlin(type.getNativeType())) {
            return Stream.empty();
        }
        Types types = ((JavaVisitorContext) context).getTypes();
        DeclaredType declaring = (DeclaredType) own.getEnclosingElement().asType();
        ExecutableType erasure = (ExecutableType) types.erasure(own.asType());
        ElementQuery<MethodElement> sameName = ElementQuery.ALL_METHODS.onlyDeclared().onlyInstance().named(method.getName());
        return JavaTypes.hierarchy(type).stream()
                .filter(ClassElement::isInterface)
                .flatMap(contract -> contract.getEnclosedElements(sameName).stream())
                .filter(candidate -> !method.getOverriddenMethods().contains(candidate)
                        && candidate.getNativeType() instanceof JavaNativeElement inherited
                        && types.isSubsignature(erasure, (ExecutableType) types.erasure(
                                types.asMemberOf(declaring, (ExecutableElement) inherited.element()))));
    }
}
