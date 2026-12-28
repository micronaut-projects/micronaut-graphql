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

import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.GraphQLScalar;
import io.micronaut.inject.ast.ClassElement;
import org.jspecify.annotations.Nullable;

import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * The type that a property, a parameter or a method declares, or a part of it, such as the type of
 * the elements of a list. For a property with accessors it is that of the accessor, and the same part
 * of the type of the field has the annotations that the accessor's lacks: whether the value can be
 * null, and the scalar that it is. A field of another type, such as one whose value the accessor
 * converts, tells nothing, and neither does one for a wildcard such as {@code ? super Book}, which
 * has the name of its bound but stands for any value.
 *
 * @param type  the type
 * @param field the type of the field, or {@code null} if there is none, or it is another type
 * @since 6.0.0
 */
record DeclaredType(ClassElement type, @Nullable ClassElement field) {

    /**
     * @param type a type that no field has annotations for
     * @return the declared type
     */
    static DeclaredType of(ClassElement type) {
        return new DeclaredType(type, null);
    }

    /**
     * @param type  the type of an accessor
     * @param field the type of its field, if it has one
     * @return the declared type
     */
    static DeclaredType of(ClassElement type, @Nullable ClassElement field) {
        boolean same = field != null && field.getName().equals(type.getName()) && field.getArrayDimensions() == type.getArrayDimensions()
                && !JavaTypes.hasLowerBound(type);
        return new DeclaredType(type, same ? field : null);
    }

    /**
     * @param part gives a part of a type, such as the type of the elements of a list, or the type itself
     * @return that part of the declared type
     */
    DeclaredType map(UnaryOperator<ClassElement> part) {
        return of(part.apply(type), field == null ? null : part.apply(field));
    }

    /**
     * @return the type whose annotations tell whether the value can be null
     */
    ClassElement nullability() {
        return annotated(JavaTypes::hasNullability);
    }

    /**
     * @return the type whose annotations tell the scalar that the value is
     */
    ClassElement scalar() {
        return annotated(candidate -> JavaTypes.typeAnnotationMetadata(candidate).hasAnnotation(GraphQLId.class)
                || JavaTypes.typeAnnotationMetadata(candidate).hasAnnotation(GraphQLScalar.class));
    }

    private ClassElement annotated(Predicate<ClassElement> isAnnotated) {
        return field != null && !isAnnotated.test(type) && isAnnotated.test(field) ? field : type;
    }
}
