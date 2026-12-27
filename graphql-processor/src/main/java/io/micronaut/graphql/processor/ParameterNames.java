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

import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

/**
 * Finds the parameters that would name an argument or an input field after the name that the
 * compiler gives a parameter whose own name is not in the class file: {@code arg0} in javac,
 * {@code param0} in Groovy and {@code p0} in KSP. A parameter of a source can have such a name.
 *
 * @since 6.0.0
 */
final class ParameterNames {

    private ParameterNames() {
    }

    /**
     * @param type    a class that input objects are built as
     * @param context the visitor context
     * @return what is wrong with the name of a parameter of its constructor, or {@code null} if each
     * can name an input field
     */
    static @Nullable String problem(ClassElement type, VisitorContext context) {
        MethodElement constructor = type.getPrimaryConstructor().orElse(null);
        ParameterElement[] parameters = constructor == null ? ParameterElement.ZERO_PARAMETER_ELEMENTS : constructor.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            String problem = parameters[i].hasAnnotation(GraphQLName.class) ? null : problem(parameters[i], i, context);
            if (problem != null) {
                return problem;
            }
        }
        return null;
    }

    /**
     * @param parameter a parameter that no annotation names
     * @param index     its index
     * @param context   the visitor context
     * @return what is wrong with the name of the parameter, or {@code null} if it can name an
     * argument or an input field
     */
    static @Nullable String problem(ParameterElement parameter, int index, VisitorContext context) {
        if (!isNameless(parameter, index, context)) {
            return null;
        }
        MethodElement method = parameter.getMethodElement();
        String owner = method.getDeclaringType().getName();
        return "Parameter " + (index + 1) + " of " + (method instanceof ConstructorElement ? "the constructor of " + owner : owner + "." + method.getName())
                + " has no name, as its class was compiled without the names of its parameters. Compile the class with the -parameters"
                + " option of javac, or name the parameter with @GraphQLName";
    }

    private static boolean isNameless(ParameterElement parameter, int index, VisitorContext context) {
        String name = parameter.getName();
        return switch (context.getLanguage()) {
            case JAVA -> name.equals("arg" + index) && !JavacClasses.isFromSource(parameter.getNativeType(), context);
            case GROOVY -> name.equals("param" + index) && !GroovyClasses.isFromSource(parameter.getNativeType());
            case KOTLIN -> name.equals("p" + index) && !KspSources.isFromSource(parameter.getMethodElement().getDeclaringType());
            default -> false;
        };
    }
}
