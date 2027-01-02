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

import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.Set;

/**
 * Names a field, a method, or a parameter that has both the {@code @Name} of MicroProfile GraphQL
 * and the {@code @JsonbProperty} of JSON-B by {@code @Name}, as MicroProfile GraphQL names it.
 * Both are mapped onto {@link GraphQLName}, and the annotation metadata keeps the value of the one
 * mapped first, which is the one the element declares first.
 *
 * <p>In the isolating processor, before the introspections of the model classes are written, so
 * that the runtime reads the same names as the schema.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class NamePrecedenceVisitor implements TypeElementVisitor<Object, Object> {

    private static final String NAME = MicroProfileAnnotationMapper.PACKAGE + "Name";
    private static final String JSONB_PROPERTY = "jakarta.json.bind.annotation.JsonbProperty";

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(NAME, JSONB_PROPERTY);
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        for (Element field : element.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared().includeHiddenElements())) {
            preferName(field);
        }
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyDeclared())) {
            preferName(method);
        }
        for (MethodElement constructor : element.getEnclosedElements(ElementQuery.CONSTRUCTORS)) {
            preferName(constructor);
        }
    }

    @Override
    public int getOrder() {
        // before the visitor that writes the introspections: the visitors with the highest order run first
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING;
    }

    /**
     * Gives an element, and the parameters of a method, the name of its {@code @Name}, if it has
     * one that the {@link GraphQLName} mapped from its annotations does not have.
     *
     * @param element a field, a method or a parameter
     */
    static void preferName(Element element) {
        element.findDeclaredAnnotation(NAME).flatMap(AnnotationValue::stringValue).filter(s -> !s.isEmpty()).ifPresent(name -> {
            AnnotationValue<GraphQLName> mapped = element.getAnnotation(GraphQLName.class);
            if (mapped != null && !name.equals(mapped.stringValue().orElse(null))) {
                // a value is not replaced by annotating the element again
                element.removeAnnotation(GraphQLName.class);
                element.annotate(GraphQLName.class, builder -> builder.members(mapped.getValues()).value(name));
            }
        });
        if (element instanceof MethodElement method) {
            for (ParameterElement parameter : method.getParameters()) {
                preferName(parameter);
            }
        }
    }
}
