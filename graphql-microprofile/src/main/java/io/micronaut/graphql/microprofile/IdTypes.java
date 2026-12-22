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
package io.micronaut.graphql.microprofile;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.Set;

/**
 * Checks where {@code @Id} of MicroProfile GraphQL is placed: MicroProfile GraphQL allows it on a
 * string, an integer or a UUID only, or on an array, a collection or an {@code Optional} of them.
 * Micronaut GraphQL would otherwise make any type an {@code ID}, which the runtime cannot convert.
 *
 * @since 6.0.0
 */
@Internal
final class IdTypes {

    /**
     * The name of {@code @Id}.
     */
    static final String ID = MicroProfileAnnotationMapper.PACKAGE + "Id";

    private static final Set<String> LEGAL = Set.of(
        "java.lang.String",
        "java.util.UUID",
        "byte", "java.lang.Byte",
        "short", "java.lang.Short",
        "int", "java.lang.Integer",
        "long", "java.lang.Long",
        "java.math.BigInteger");

    /**
     * The types that a method returns to give its value later, or its values, as the annotation
     * processor of Micronaut GraphQL unwraps them.
     */
    private static final Set<String> ASYNC = Set.of(
        "java.util.concurrent.CompletionStage",
        "java.util.concurrent.CompletableFuture",
        "reactor.core.publisher.Mono",
        "reactor.core.publisher.Flux",
        "io.reactivex.rxjava3.core.Single",
        "io.reactivex.rxjava3.core.Maybe",
        "io.reactivex.rxjava3.core.Flowable",
        "io.reactivex.rxjava3.core.Observable",
        "io.smallrye.mutiny.Uni",
        "io.smallrye.mutiny.Multi",
        "kotlinx.coroutines.Deferred",
        "kotlinx.coroutines.flow.Flow",
        "org.reactivestreams.Publisher",
        "java.util.concurrent.Flow.Publisher");

    private IdTypes() {
    }

    /**
     * Fails the build if the element has {@code @Id} on a type that MicroProfile GraphQL does not
     * allow it on.
     *
     * @param element a field, a method or a parameter
     * @param context the visitor context
     * @return whether the element is legal
     */
    static boolean check(Element element, VisitorContext context) {
        if (!element.hasDeclaredAnnotation(ID)) {
            return true;
        }
        ClassElement type = valueType(element);
        if (type == null) {
            return true;
        }
        ClassElement leaf = leaf(type);
        if (LEGAL.contains(leaf.getName())) {
            return true;
        }
        context.fail("@Id of MicroProfile GraphQL is allowed on a String, an integer type (byte, short, int, long or"
            + " BigInteger, or their wrappers) or a UUID only, or on an array, a collection or an Optional of them, not on "
            + leaf.getName(), element);
        return false;
    }

    /**
     * @return the type of the value the element stands for: the type of a field or a parameter, the
     * return type of a method, or the parameter type of a setter
     */
    private static ClassElement valueType(Element element) {
        if (element instanceof MethodElement method) {
            ParameterElement[] parameters = method.getParameters();
            if (method.isSuspend() && parameters.length > 0
                && parameters[parameters.length - 1].getType().getName().equals("kotlin.coroutines.Continuation")) {
                // the result of a suspend function, inside its continuation
                return parameters[parameters.length - 1].getGenericType().getFirstTypeArgument().orElse(null);
            }
            if (method.getParameters().length == 1 && "void".equals(method.getReturnType().getName())) {
                return method.getParameters()[0].getGenericType();
            }
            return laterValue(method.getGenericReturnType());
        }
        if (element instanceof io.micronaut.inject.ast.TypedElement typed) {
            return typed.getGenericType();
        }
        return null;
    }

    /**
     * @return the type of the value of a method that gives it later, such as a {@code CompletionStage},
     * or of the values of a {@code Publisher}, or the type itself
     */
    private static ClassElement laterValue(ClassElement type) {
        if (ASYNC.contains(type.getName()) || type.isAssignable("java.util.concurrent.CompletionStage")
            || type.isAssignable("org.reactivestreams.Publisher")) {
            return type.getFirstTypeArgument().orElse(type);
        }
        return type;
    }

    /**
     * @param type a type
     * @return the type of the elements of an array, a collection or an {@code Optional}, at any
     * depth, or the type itself
     */
    static ClassElement leaf(ClassElement type) {
        ClassElement current = type;
        while (true) {
            if (current.isArray()) {
                current = current.fromArray();
            } else if (current.isAssignable(Iterable.class) || current.getName().equals("java.util.Optional")) {
                ClassElement next = current.getFirstTypeArgument().orElse(null);
                if (next == null) {
                    return current;
                }
                current = next;
            } else {
                return current;
            }
        }
    }
}
