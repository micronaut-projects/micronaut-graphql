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

import io.micronaut.ast.groovy.visitor.GroovyNativeElement;
import org.codehaus.groovy.ast.AnnotationNode;
import org.codehaus.groovy.ast.ClassNode;

/**
 * Tells the classes that a Groovy resolver uses apart: a Kotlin class, such as one from a library,
 * as Micronaut keeps no {@code kotlin.Metadata} annotation in its annotation metadata, but the class
 * node read from the class file has it, and a class compiled from its source. Loaded only when the processor runs in Groovy, which puts Micronaut's
 * Groovy visitor on the path.
 *
 * @since 6.0.0
 */
final class GroovyClasses {

    private static final String KOTLIN_METADATA = "kotlin.Metadata";

    private GroovyClasses() {
    }

    /**
     * @param nativeType the native type of a class element
     * @return whether it is a Kotlin class
     */
    static boolean isKotlin(Object nativeType) {
        if (nativeType instanceof GroovyNativeElement element && element.annotatedNode() instanceof ClassNode node) {
            for (AnnotationNode annotation : node.redirect().getAnnotations()) {
                if (KOTLIN_METADATA.equals(annotation.getClassNode().getName())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * @param nativeType the native type of a class element
     * @return whether it has a lazy property with an annotation, which is on a field that its class element
     * does not have, whose name starts with {@code $}
     */
    static boolean hasLazyProperty(Object nativeType) {
        return nativeType instanceof GroovyNativeElement element && element.annotatedNode() instanceof ClassNode node
                && node.getFields().stream().anyMatch(field -> field.getName().startsWith("$") && !field.getAnnotations().isEmpty());
    }

    /**
     * @param nativeType the native type of a class element or of a parameter element
     * @return whether the class, or the one that has the parameter, is known to be compiled from its source
     */
    static boolean isFromSource(Object nativeType) {
        if (nativeType instanceof GroovyNativeElement.Parameter parameter) {
            return parameter.methodNode().getDeclaringClass().isPrimaryClassNode();
        }
        return nativeType instanceof GroovyNativeElement element && element.annotatedNode() instanceof ClassNode node
                && node.redirect().isPrimaryClassNode();
    }
}
