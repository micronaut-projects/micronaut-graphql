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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * How the processor classifies Java types.
 *
 * @since 6.0.0
 */
final class JavaTypes {

    static final String OPTIONAL = "java.util.Optional";
    static final String OPTIONAL_INT = "java.util.OptionalInt";
    static final String OPTIONAL_LONG = "java.util.OptionalLong";
    static final String OPTIONAL_DOUBLE = "java.util.OptionalDouble";
    static final String INPUT_VALUE = "io.micronaut.graphql.binding.InputValue";
    static final String INTROSPECTED = "io.micronaut.core.annotation.Introspected";
    static final String CONTINUATION = "kotlin.coroutines.Continuation";
    static final String NULL_MARKED = "org.jspecify.annotations.NullMarked";

    static final String BATCH_LOADER_ENVIRONMENT = "org.dataloader.BatchLoaderEnvironment";

    /**
     * Types that give one value later.
     */
    private static final Set<String> SINGLE = Set.of(
            "java.util.concurrent.CompletionStage",
            "java.util.concurrent.CompletableFuture",
            "reactor.core.publisher.Mono",
            "io.reactivex.rxjava3.core.Single",
            "io.reactivex.rxjava3.core.Maybe",
            "io.smallrye.mutiny.Uni",
            "kotlinx.coroutines.Deferred");

    /**
     * Types that give any number of values.
     */
    private static final Set<String> MULTI = Set.of(
            "org.reactivestreams.Publisher",
            "java.util.concurrent.Flow.Publisher",
            "java.util.concurrent.Flow$Publisher",
            "reactor.core.publisher.Flux",
            "io.reactivex.rxjava3.core.Flowable",
            "io.reactivex.rxjava3.core.Observable",
            "io.smallrye.mutiny.Multi",
            "kotlinx.coroutines.flow.Flow");

    /**
     * Parameter types that are bound from the execution, not from field arguments.
     */
    private static final Set<String> ENVIRONMENT = Set.of(
            "graphql.schema.DataFetchingEnvironment",
            "graphql.GraphQLContext",
            "graphql.schema.DataFetchingFieldSelectionSet",
            "java.util.Locale",
            "io.micronaut.graphql.GraphQLRequest",
            "org.dataloader.DataLoader",
            CONTINUATION);

    /**
     * Parameter types a batch method may take besides its source list.
     */
    private static final Set<String> BATCH_ENVIRONMENT = Set.of(
            "io.micronaut.graphql.GraphQLRequest",
            "java.util.Locale",
            "org.dataloader.BatchLoaderEnvironment",
            CONTINUATION);

    private static final String HTTP_REQUEST = "io.micronaut.http.HttpRequest";

    private static final String FLOW_PUBLISHER = "java.util.concurrent.Flow.Publisher";

    /**
     * The types that declare the elements of the collections and multi-value types that implement them.
     */
    private static final List<String> ELEMENT_SUPERTYPES = List.of(
            "org.reactivestreams.Publisher",
            FLOW_PUBLISHER,
            "java.util.concurrent.Flow$Publisher",
            "kotlinx.coroutines.flow.Flow",
            "java.lang.Iterable");

    private JavaTypes() {
    }

    /**
     * @param type a type
     * @return whether it gives one value later: a single-value type, or a subtype of one, such as
     * a class that extends {@code Mono}
     */
    static boolean isSingle(ClassElement type) {
        return singleType(type) != null;
    }

    /**
     * @param type a type
     * @return whether it publishes any number of values: a multi-value type, or a type that
     * implements the Reactive Streams or the JDK {@code Publisher}, and is not single-valued
     */
    static boolean isMulti(ClassElement type) {
        return MULTI.contains(type.getName())
                || (type.isAssignable("org.reactivestreams.Publisher") || type.isAssignable(FLOW_PUBLISHER)
                        || type.isAssignable("java.util.concurrent.Flow$Publisher"))
                && !isSingle(type);
    }

    /**
     * @param type a single-value type, or a subtype of one
     * @return the type of the value it gives, as the single-value type that it is or extends declares
     * it, or {@code null} if that is not declared
     */
    static @Nullable ClassElement singleValue(ClassElement type) {
        String single = singleType(type);
        if (single == null) {
            return null;
        }
        if (single.equals(type.getName())) {
            return type.getFirstTypeArgument().orElse(null);
        }
        return type.getTypeArguments(single).values().stream().findFirst().orElse(null);
    }

    private static @Nullable String singleType(ClassElement type) {
        if (SINGLE.contains(type.getName())) {
            return type.getName();
        }
        for (String single : SINGLE) {
            if (type.isAssignable(single)) {
                return single;
            }
        }
        return null;
    }

    static boolean isMap(ClassElement type) {
        return type.isAssignable("java.util.Map");
    }

    /**
     * @param method a method element
     * @return the declared return type, or for a Kotlin {@code suspend} function, the result type
     * inside its trailing {@code Continuation} parameter
     */
    static ClassElement unwrapSuspendResult(MethodElement method) {
        if (method.isSuspend()) {
            ParameterElement[] parameters = method.getParameters();
            if (parameters.length > 0) {
                ParameterElement last = parameters[parameters.length - 1];
                if (last.getGenericType().getName().equals(CONTINUATION)) {
                    return last.getGenericType().getFirstTypeArgument().orElse(ClassElement.of(Object.class));
                }
            }
        }
        return method.getGenericReturnType();
    }

    /**
     * @param type a type
     * @return whether it is a {@link java.util.concurrent.Future} that cannot be awaited
     * without blocking, as it is not a {@link java.util.concurrent.CompletionStage}
     */
    static boolean isBlockingFuture(ClassElement type) {
        return type.isAssignable("java.util.concurrent.Future") && !type.isAssignable("java.util.concurrent.CompletionStage");
    }

    /**
     * @param type a type
     * @return whether it is a {@link java.util.List}, whose order a positional batch result needs
     */
    static boolean isList(ClassElement type) {
        return !type.isArray() && type.isAssignable("java.util.List");
    }

    static boolean isCollection(ClassElement type) {
        return type.isArray() || type.isAssignable("java.lang.Iterable") && !isMap(type);
    }

    static boolean isEnvironment(ClassElement type) {
        return ENVIRONMENT.contains(type.getName()) || type.isAssignable(HTTP_REQUEST);
    }

    static boolean isBatchEnvironment(ClassElement type) {
        return BATCH_ENVIRONMENT.contains(type.getName()) || type.isAssignable(HTTP_REQUEST);
    }

    /**
     * @param type a collection, array or multi-value type
     * @return the type of its elements, as the {@code Iterable} or {@code Publisher} that it is or
     * implements declares it, since a subtype's own type arguments, such as the {@code M} of a
     * {@code class Events<M> extends SubmissionPublisher<Book>}, need not be its elements
     */
    static ClassElement elementType(ClassElement type) {
        if (type.isArray()) {
            return type.fromArray();
        }
        ClassElement own = type.getFirstTypeArgument().orElse(ClassElement.of(Object.class));
        // the JDK's collections and publishers, and the known multi-value types, publish their own
        // type argument
        if (MULTI.contains(type.getName()) || type.getName().startsWith("java.")) {
            return own;
        }
        for (String supertype : ELEMENT_SUPERTYPES) {
            if (type.isAssignable(supertype)) {
                ClassElement element = type.getTypeArguments(supertype).values().stream().findFirst().orElse(null);
                // a type parameter of the type, such as the T of interface Events<M, T> extends
                // Publisher<T>, is a placeholder resolved to the type argument it is given
                if (element instanceof GenericPlaceholderElement placeholder) {
                    element = placeholder.getResolved().orElse(null);
                }
                // the type it is given, Object included, as for a Publisher<Object>; a type variable
                // that nothing resolves leaves the type's own type argument
                if (element != null && !element.isTypeVariable() && !element.isGenericPlaceholder()) {
                    return element;
                }
            }
        }
        return own;
    }

    /**
     * @param type a type
     * @return its type arguments, in declaration order
     */
    static List<ClassElement> typeArguments(ClassElement type) {
        return new ArrayList<>(type.getTypeArguments().values());
    }

    /**
     * @param type a type
     * @return whether it stands for any value, such as {@code Object} or a type variable
     */
    static boolean isUntyped(ClassElement type) {
        return type.getName().equals("java.lang.Object") || type.isTypeVariable() || type.isGenericPlaceholder();
    }

    /**
     * @param element an element
     * @param type    its type
     * @return whether a nullable annotation marks the element or its type
     */
    static boolean isNullable(Element element, ClassElement type) {
        return isNullable(element.getAnnotationMetadata()) || isNullable(type.getTypeAnnotationMetadata());
    }

    /**
     * @param type a type
     * @return whether a nullable annotation marks the type
     */
    static boolean isNullableType(ClassElement type) {
        return isNullable(type.getTypeAnnotationMetadata());
    }

    /**
     * @param element an element
     * @param type    its type
     * @return whether the element is explicitly non-null or falls under JSpecify {@code @NullMarked}
     * without a {@code @Nullable} annotation
     */
    static boolean isNonNull(Element element, ClassElement type) {
        if (hasNonNullAnnotation(element.getAnnotationMetadata()) || hasNonNullAnnotation(type.getTypeAnnotationMetadata())) {
            return true;
        }
        if (isNullable(element, type)) {
            return false;
        }
        return isNullMarked(element);
    }

    static boolean isNullMarked(Element element) {
        if (element.getAnnotationMetadata().hasAnnotation(NULL_MARKED)) {
            return true;
        }
        ClassElement owner = null;
        if (element instanceof ClassElement ce) {
            owner = ce;
        } else if (element instanceof MemberElement me) {
            owner = me.getOwningType();
        } else if (element instanceof ParameterElement pe) {
            MethodElement method = pe.getMethodElement();
            if (method.getAnnotationMetadata().hasAnnotation(NULL_MARKED)) {
                return true;
            }
            owner = method.getOwningType();
        }
        if (owner != null) {
            if (owner.getAnnotationMetadata().hasAnnotation(NULL_MARKED)) {
                return true;
            }
            return owner.getPackage().getAnnotationMetadata().hasAnnotation(NULL_MARKED);
        }
        return false;
    }

    private static boolean hasNonNullAnnotation(AnnotationMetadata annotationMetadata) {
        if (annotationMetadata.hasStereotype(AnnotationUtil.NON_NULL)) {
            return true;
        }
        for (String name : annotationMetadata.getAnnotationNames()) {
            if (name.endsWith(".NonNull") || name.endsWith(".NotNull") || name.endsWith(".Nonnull")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNullable(AnnotationMetadata annotationMetadata) {
        if (annotationMetadata.hasStereotype(AnnotationUtil.NULLABLE)) {
            return true;
        }
        for (String name : annotationMetadata.getAnnotationNames()) {
            if (name.endsWith(".Nullable")) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param type a type
     * @return the name of the GraphQL type it maps to
     */
    static String graphQLName(ClassElement type) {
        return type.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElseGet(type::getSimpleName);
    }

    /**
     * @param element a parameter or property
     * @param name    its Java name
     * @return its GraphQL name
     */
    static String graphQLName(Element element, String name) {
        return element.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(name);
    }
}
