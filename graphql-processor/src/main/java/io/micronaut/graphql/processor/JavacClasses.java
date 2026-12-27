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
import io.micronaut.inject.visitor.VisitorContext;

import javax.lang.model.element.Element;
import javax.tools.JavaFileObject;

/**
 * Tells the classes that javac compiles from their sources from those it reads from class files.
 * Loaded only when the processor runs in javac, which puts Micronaut's Java visitor on the path.
 *
 * @since 6.0.0
 */
final class JavacClasses {

    private JavacClasses() {
    }

    /**
     * @param nativeType the native type of an element
     * @param context    the visitor context
     * @return whether the class that has the element is known to be compiled from its source
     */
    static boolean isFromSource(Object nativeType, VisitorContext context) {
        if (!(nativeType instanceof JavaNativeElement nativeElement) || !(context instanceof JavaVisitorContext javaContext)) {
            return false;
        }
        Element element = nativeElement.element();
        try {
            return javaContext.getElements().getFileObjectOf(element).getKind() == JavaFileObject.Kind.SOURCE;
        } catch (UnsupportedOperationException | IllegalArgumentException e) {
            // a compiler that does not tell, or an element without a file
            return false;
        }
    }
}
