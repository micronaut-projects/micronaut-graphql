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

import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.annotation.GraphQLError;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.WildcardElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.Collection;
import java.util.List;

/**
 * Checks the {@link GraphQLError} methods of any class when the application compiles, with the
 * rules that the runtime applies to them when the application starts, so that an invalid method
 * fails the build rather than the startup. The runtime keeps its checks for the classes that are
 * compiled without this processor.
 *
 * @since 6.0.0
 */
@Internal
public final class GraphQLErrorVisitor implements TypeElementVisitor<Object, GraphQLError> {

    private static final String THROWABLE = "java.lang.Throwable";
    private static final String COLLECTION = "java.util.Collection";
    private static final String OBJECT = "java.lang.Object";
    private static final String GRAPHQL_ERROR = "graphql.GraphQLError";
    private static final String ENVIRONMENT = "graphql.schema.DataFetchingEnvironment";

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    @Override
    public void visitMethod(MethodElement method, VisitorContext context) {
        String prefix = "The @GraphQLError method " + method.getDeclaringType().getName() + "." + method.getName() + " is invalid: ";
        if (method.isSuspend()) {
            context.fail(prefix + "it cannot be a suspend function, as it is called without a coroutine", method);
            return;
        }
        ParameterElement[] parameters = method.getParameters();
        if (parameters.length == 0) {
            context.fail(prefix + "its first parameter must be the exception it handles", method);
        } else if (!isA(parameters[0].getGenericType(), THROWABLE)) {
            context.fail(prefix + "its first parameter must be the exception it handles", parameters[0]);
        }
        checkReturnType(method, prefix, context);
        for (int i = 1; i < parameters.length; i++) {
            ClassElement type = bound(parameters[i].getGenericType());
            // the runtime gives these exact types, and no subtype of them
            if (type.isArray() || !type.getName().equals(ENVIRONMENT) && !type.getName().equals(GRAPHQL_ERROR)) {
                context.fail(prefix + "a parameter after the exception can only be the DataFetchingEnvironment or the graphql.GraphQLError",
                        parameters[i]);
            }
        }
    }

    private static void checkReturnType(MethodElement method, String prefix, VisitorContext context) {
        ClassElement returned = method.getGenericReturnType();
        if (!isA(returned, GRAPHQL_ERROR) && !isA(returned, COLLECTION)) {
            context.fail(prefix + "it must return a graphql.GraphQLError or a list of them", method);
        } else if (isA(returned, COLLECTION)) {
            // as at runtime: the type argument of the declared type, if it has one; a raw collection,
            // or one of Object, is checked as the method returns it
            Collection<ClassElement> typeArguments = returned.getTypeArguments().values();
            if (typeArguments.size() == 1) {
                ClassElement element = bound(typeArguments.iterator().next());
                if (!element.getName().equals(OBJECT) && !isA(element, GRAPHQL_ERROR)) {
                    context.fail(prefix + "it must return a graphql.GraphQLError or a list of them, not a collection of "
                            + element.getName(), method);
                }
            }
        }
    }

    /**
     * @param type a type
     * @param name the name of a class
     * @return whether the type, or the bound of a type variable or wildcard, is the class or a subtype of it
     */
    private static boolean isA(ClassElement type, String name) {
        ClassElement bound = bound(type);
        return !bound.isArray() && !bound.isPrimitive() && bound.isAssignable(name);
    }

    /**
     * @param type a type
     * @return the upper bound of a type variable or a wildcard, which the runtime resolves it to, or the type itself
     */
    private static ClassElement bound(ClassElement type) {
        if (type instanceof WildcardElement wildcard) {
            List<? extends ClassElement> bounds = wildcard.getUpperBounds();
            return bounds.isEmpty() ? ClassElement.of(Object.class) : bound(bounds.get(0));
        }
        if (type instanceof GenericPlaceholderElement placeholder) {
            ClassElement resolved = placeholder.getResolved().orElse(null);
            if (resolved != null && resolved != type) {
                return bound(resolved);
            }
            List<? extends ClassElement> bounds = placeholder.getBounds();
            return bounds.isEmpty() ? ClassElement.of(Object.class) : bound(bounds.get(0));
        }
        return type;
    }
}
