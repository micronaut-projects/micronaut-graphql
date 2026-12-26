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
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.GenericElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.WildcardElement;

import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;

/**
 * How the processor classifies Java types.
 *
 * @since 6.0.0
 */
final class JavaTypes {

    static final String OBJECT = "java.lang.Object";
    static final String OPTIONAL = "java.util.Optional";
    static final String OPTIONAL_INT = "java.util.OptionalInt";
    static final String OPTIONAL_LONG = "java.util.OptionalLong";
    static final String OPTIONAL_DOUBLE = "java.util.OptionalDouble";
    static final String INPUT_VALUE = "io.micronaut.graphql.binding.InputValue";
    static final String INTROSPECTED = "io.micronaut.core.annotation.Introspected";
    static final String CONTINUATION = "kotlin.coroutines.Continuation";
    static final String NULL_MARKED = "org.jspecify.annotations.NullMarked";
    static final String MICRONAUT_NULL_MARKED = "io.micronaut.core.annotation.NullMarked";
    static final String NULL_UNMARKED = "org.jspecify.annotations.NullUnmarked";
    static final String MICRONAUT_NULL_UNMARKED = "io.micronaut.core.annotation.NullUnmarked";

    static final String BATCH_LOADER_ENVIRONMENT = "org.dataloader.BatchLoaderEnvironment";

    /**
     * The access annotation of Micronaut Security, whose rules are checked for each field.
     */
    static final String SECURED = "io.micronaut.security.annotation.Secured";

    /**
     * The Jakarta access annotation that grants roles.
     */
    static final String ROLES_ALLOWED = "jakarta.annotation.security.RolesAllowed";

    /**
     * The Jakarta access annotation that permits everyone.
     */
    static final String PERMIT_ALL = "jakarta.annotation.security.PermitAll";

    private static final String DENY_ALL = "jakarta.annotation.security.DenyAll";

    private static final String HTTP_REQUEST = "io.micronaut.http.HttpRequest";

    /**
     * The user of the request, such as Micronaut Security's {@code Authentication}, which is bound
     * from the HTTP request, not from field arguments.
     */
    private static final String PRINCIPAL = "java.security.Principal";

    private static final String REACTIVE_PUBLISHER = "org.reactivestreams.Publisher";
    private static final String FLOW_PUBLISHER = "java.util.concurrent.Flow.Publisher";
    /**
     * {@link #FLOW_PUBLISHER} by its binary name.
     */
    private static final String FLOW_PUBLISHER_BINARY = "java.util.concurrent.Flow$Publisher";

    /**
     * The annotations whose access rules are checked for resolver methods, and for the properties
     * that the default property fetcher reads through bean introspection.
     */
    static final List<String> ACCESS_ANNOTATIONS = List.of(
            SECURED,
            ROLES_ALLOWED,
            PERMIT_ALL,
            DENY_ALL);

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
            REACTIVE_PUBLISHER,
            FLOW_PUBLISHER,
            FLOW_PUBLISHER_BINARY,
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
            BATCH_LOADER_ENVIRONMENT,
            CONTINUATION);

    /**
     * The types that declare the elements of the collections and multi-value types that implement them.
     */
    private static final List<String> ELEMENT_SUPERTYPES = List.of(
            REACTIVE_PUBLISHER,
            FLOW_PUBLISHER,
            FLOW_PUBLISHER_BINARY,
            "kotlinx.coroutines.flow.Flow",
            "java.lang.Iterable");

    private static final String SUPER = "? super ";
    private static final String EXTENDS = "? extends ";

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
        if (type.isArray()) {
            // the name of an array is that of its elements
            return false;
        }
        return MULTI.contains(type.getName())
                || (type.isAssignable(REACTIVE_PUBLISHER) || type.isAssignable(FLOW_PUBLISHER)
                        || type.isAssignable(FLOW_PUBLISHER_BINARY))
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
        if (type.isArray()) {
            return null;
        }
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

    /**
     * @param type a type
     * @param name the name of a class
     * @return whether the type is that class, rather than an array of it, whose name is the same
     */
    static boolean isNamed(ClassElement type, String name) {
        return !isArray(type) && type.getName().equals(name);
    }

    /**
     * @param type a type
     * @return the type that an {@code Optional}, or an {@code OptionalInt}, {@code OptionalLong} or
     * {@code OptionalDouble}, wraps, whose value is nullable, or the type itself if it is none of
     * them, such as an array of them, whose elements are unwrapped one by one
     */
    static ClassElement unwrapOptional(ClassElement type) {
        if (isArray(type)) {
            return type;
        }
        return switch (type.getName()) {
            case OPTIONAL -> elementType(type);
            case OPTIONAL_INT -> PrimitiveElement.INT;
            case OPTIONAL_LONG -> PrimitiveElement.LONG;
            case OPTIONAL_DOUBLE -> PrimitiveElement.DOUBLE;
            default -> type;
        };
    }

    /**
     * @param type the type of an argument, an input field, or an element of a list of either
     * @return the type that an {@code Optional}, an {@code InputValue} or an {@code OptionalInt},
     * {@code OptionalLong} or {@code OptionalDouble} wraps, whose value is nullable, or the type
     * itself if it is none of them
     */
    static ClassElement unwrapInput(ClassElement type) {
        ClassElement unwrapped = isNamed(type, OPTIONAL) || isNamed(type, INPUT_VALUE)
                ? elementType(type) : type;
        return unwrapOptional(unwrapped);
    }

    /**
     * @return whether the type is an array, or a wildcard that an array bounds, which has the name of
     * its elements but does not call itself an array
     */
    private static boolean isArray(ClassElement type) {
        return type.isArray() || resolved(type).isArray();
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

    /**
     * @param type a class
     * @return its name with its type arguments and array dimensions, such as {@code test.Box<test.Book[]>}, which tells
     * the GraphQL types of two uses of a generic class apart
     */
    static String describe(ClassElement type) {
        return describe(type, new HashSet<>());
    }

    /**
     * @param type      a type
     * @param variables the type variables whose bounds are being described, around this type
     */
    private static String describe(ClassElement type, Set<String> variables) {
        String variable = type instanceof GenericPlaceholderElement placeholder ? placeholder.getVariableName() : null;
        if (variable != null && !variables.add(variable)) {
            // a recursive bound, such as T extends Comparable<T>, is described once: written
            // type arguments, however deeply nested, are finite and described in full
            return variable;
        }
        try {
            ClassElement lower = lowerBound(type);
            if (lower != null) {
                // the wildcard has the name of the bound, but not only its values
                return SUPER + describe(lower, variables);
            }
            // the name of an array class omits its dimensions, which give it a different GraphQL type
            String dimensions = "[]".repeat(type.getArrayDimensions());
            Map<String, ClassElement> arguments = type.getTypeArguments();
            if (arguments.isEmpty()) {
                return type.getName() + dimensions;
            }
            StringJoiner joiner = new StringJoiner(", ", type.getName() + "<", ">" + dimensions);
            arguments.values().forEach(argument -> joiner.add(describe(argument, variables)));
            return joiner.toString();
        } finally {
            if (variable != null) {
                variables.remove(variable);
            }
        }
    }

    /**
     * @param type a class
     * @param name the name of one of its properties or record components
     * @return whether the property is annotated with {@code @GraphQLIgnore}
     */
    static boolean isIgnored(ClassElement type, String name) {
        for (PropertyElement property : type.getBeanProperties()) {
            if (property.getName().equals(name)) {
                return property.hasAnnotation("io.micronaut.graphql.annotation.GraphQLIgnore");
            }
        }
        return false;
    }

    /**
     * @param element a type, a method or a property, or its annotations
     * @return whether it has an access annotation, directly or as a stereotype
     */
    static boolean hasAccessAnnotation(AnnotationMetadata element) {
        for (String annotation : ACCESS_ANNOTATIONS) {
            if (element.hasStereotype(annotation)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param element an element with an access annotation, or its annotations
     * @return whether its rule keeps any user out, unlike {@code @PermitAll} and
     * {@code @Secured("isAnonymous()")}
     */
    static boolean restrictsAccess(AnnotationMetadata element) {
        if (element.hasStereotype(DENY_ALL) || element.hasStereotype(ROLES_ALLOWED)) {
            return true;
        }
        return element.hasStereotype(SECURED) && restrictsAccess(List.of(element.stringValues(SECURED)));
    }

    /**
     * @param rules the rules of {@code @Secured}
     * @return whether they keep any user out
     */
    static boolean restrictsAccess(List<String> rules) {
        return rules.contains("denyAll()") || !rules.contains("isAnonymous()");
    }

    /**
     * @param type a type
     * @return the type, its superclasses and its interfaces, and theirs
     */
    static Set<ClassElement> hierarchy(ClassElement type) {
        Set<ClassElement> types = new LinkedHashSet<>();
        Set<String> seen = new HashSet<>();
        Deque<ClassElement> pending = new ArrayDeque<>();
        pending.add(type);
        while (!pending.isEmpty()) {
            ClassElement current = pending.poll();
            if (current.getName().equals(OBJECT) || !seen.add(current.getName())) {
                continue;
            }
            types.add(current);
            current.getSuperType().ifPresent(pending::add);
            pending.addAll(current.getInterfaces());
        }
        return types;
    }

    static boolean isCollection(ClassElement type) {
        return type.isArray() || type.isAssignable("java.lang.Iterable") && !isMap(type);
    }

    static boolean isEnvironment(ClassElement type) {
        return ENVIRONMENT.contains(type.getName()) || type.isAssignable(HTTP_REQUEST) || isPrincipal(type);
    }

    static boolean isBatchEnvironment(ClassElement type) {
        return BATCH_ENVIRONMENT.contains(type.getName()) || type.isAssignable(HTTP_REQUEST) || isPrincipal(type);
    }

    /**
     * @param type the type of a parameter
     * @return whether it is the user of the request, such as an {@code Authentication}, or an
     * {@code Optional} of one
     */
    private static boolean isPrincipal(ClassElement type) {
        if (type.getName().equals(OPTIONAL)) {
            return type.getFirstTypeArgument().filter(argument -> argument.isAssignable(PRINCIPAL)).isPresent();
        }
        return type.isAssignable(PRINCIPAL);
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
                ClassElement element = supertypeArgument(type, supertype, 0);
                if (element != null) {
                    return element;
                }
            }
        }
        return own;
    }

    /**
     * @return the type argument of a supertype of the type, Object or a wildcard included, as for a
     * {@code Publisher<Object>}, or {@code null} for a type variable that nothing resolves
     */
    private static @Nullable ClassElement supertypeArgument(ClassElement type, String supertype, int index) {
        List<ClassElement> arguments = new ArrayList<>(type.getTypeArguments(supertype).values());
        ClassElement argument = index < arguments.size() ? arguments.get(index) : null;
        // a type parameter of the type, such as the T of interface Events<M, T> extends
        // Publisher<T>, is a placeholder resolved to the type argument it is given
        if (argument instanceof GenericPlaceholderElement placeholder) {
            argument = placeholder.getResolved().orElse(null);
        }
        return argument != null && (wildcard(argument) != null || !argument.isTypeVariable() && !argument.isGenericPlaceholder())
                ? argument : null;
    }

    /**
     * @param type a map
     * @return the type of its keys, see {@link #mapArgument}
     */
    static ClassElement mapKey(ClassElement type) {
        return mapArgument(type, 0);
    }

    /**
     * @param type the result of a batched method, a map or a list
     * @return the type of the value that it has for each object
     */
    static ClassElement batchedValue(ClassElement type) {
        return isMap(type) ? mapArgument(type, 1) : elementType(type);
    }

    /**
     * @return the type of the keys or values of a map, as the {@code Map} that it is declares them,
     * since a subtype such as {@code class Titles extends HashMap<Book, String>} has no type
     * arguments of its own, and another can have them in another order
     */
    private static ClassElement mapArgument(ClassElement type, int index) {
        List<ClassElement> own = typeArguments(type);
        // the maps of the JDK that have two type arguments give them as those of the Map
        boolean givesOwn = type.getName().startsWith("java.") && own.size() == 2;
        ClassElement argument = givesOwn ? own.get(index) : supertypeArgument(type, "java.util.Map", index);
        return argument != null ? argument : ClassElement.of(Object.class);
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
        if (type instanceof GenericPlaceholderElement placeholder) {
            return placeholder.getResolved().map(JavaTypes::isUntyped).orElse(true);
        }
        return type.getName().equals(OBJECT) || type.isTypeVariable();
    }

    /**
     * @param method a method
     * @return the method with its own annotations, and those of the methods it overrides, only: the
     * annotations of a {@link MethodElement} otherwise include those of its class
     */
    static MethodElement withoutClassAnnotations(MethodElement method) {
        // only a hierarchy replaces the annotations of the class too
        return method.withAnnotationMetadata(
                new AnnotationMetadataHierarchy(AnnotationMetadata.EMPTY_METADATA, method.getMethodAnnotationMetadata()));
    }

    /**
     * @param type a wildcard, or a type variable or an optional value that is given one
     * @return the type that its values have, such as the {@code Book} of {@code ? extends Book}, or
     * {@code null} if nothing tells it: for {@code ?}, and for {@code ? super Book}, whose values
     * can be of any supertype. The type can call itself a type variable, as the wildcard does
     */
    static @Nullable ClassElement upperBound(ClassElement type) {
        ClassElement bound = bound(type);
        ClassElement value = bound == null ? null : unwrapInput(bound);
        return value == null || value == bound ? bound : upperBound(value);
    }

    /**
     * @return the {@link #upperBound} of a type, which can be an optional value
     */
    private static @Nullable ClassElement bound(ClassElement type) {
        // the elements of an array of a type variable, such as T[], have a bound, not the array
        if (type instanceof WildcardElement || type instanceof GenericPlaceholderElement && !type.isArray()) {
            ClassElement bound = lowerBound(type) != null ? null : ((GenericElement) type).getResolved().orElse(null);
            return bound == null || bound == type ? null : bound(bound);
        }
        return type.getName().equals(OBJECT) ? null : type;
    }

    /**
     * @param type a type
     * @return whether nothing tells the type of its values: for {@code Object}, for a wildcard
     * without an upper bound, such as {@code ?} or {@code ? super Book}, and for a type variable that
     * is given neither a type nor such a bound
     */
    static boolean isUnbounded(ClassElement type) {
        return bound(type) == null;
    }

    /**
     * @param type a type
     * @return the type that the schema has for it: the bound of a wildcard such as
     * {@code ? extends Book}, or of a type variable that is given one, {@code Object} for a wildcard
     * that is {@link #isUnbounded}, or else the type itself
     */
    static ClassElement withoutWildcard(ClassElement type) {
        if (wildcard(type) == null) {
            return type;
        }
        ClassElement bound = bound(type);
        return bound != null ? bound : ClassElement.of(Object.class);
    }

    /**
     * @param type a type
     * @return the wildcard that it is, or that it is given if it is a type variable, or {@code null}
     */
    static @Nullable WildcardElement wildcard(ClassElement type) {
        if (type instanceof GenericPlaceholderElement placeholder && !type.isArray()) {
            return placeholder.getResolved().map(JavaTypes::wildcard).orElse(null);
        }
        return type instanceof WildcardElement wildcard ? wildcard : null;
    }

    private static @Nullable ClassElement lowerBound(ClassElement type) {
        WildcardElement wildcard = wildcard(type);
        return wildcard == null || wildcard.getLowerBounds().isEmpty() ? null : wildcard.getLowerBounds().get(0);
    }

    /**
     * @param wildcard a wildcard
     * @return the wildcard as Java writes it, such as {@code ? super test.Book}
     */
    static String describeWildcard(WildcardElement wildcard) {
        ClassElement lower = lowerBound(wildcard);
        if (lower != null) {
            return SUPER + describeBound(lower);
        }
        return wildcard.hasExplicitUpperBound() ? EXTENDS + describeBound(wildcard.getUpperBounds().get(0)) : "?";
    }

    private static String describeBound(ClassElement bound) {
        // a type variable that nothing resolves has the name of its own bound
        return bound instanceof GenericPlaceholderElement variable && variable.getResolved().isEmpty()
                ? variable.getVariableName() : describe(bound);
    }

    /**
     * @param wildcard a wildcard that can stand for any value
     * @return what to declare instead: the bound that it has, if that is a type of the schema
     */
    static String insteadOf(WildcardElement wildcard) {
        ClassElement lower = lowerBound(wildcard);
        if (lower == null || upperBound(lower) == null) {
            return "a concrete type";
        }
        return describe(lower) + " or " + EXTENDS + describe(lower);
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
     * Whether a nullable annotation marks the result of a Kotlin {@code suspend} function. KSP gives
     * the function as it is declared, so its annotations are those of its result. Kapt gives its
     * Java signature instead, whose {@code Object} Kotlin annotates {@code @Nullable} whatever the
     * result, so the annotations of the function say nothing of its result, and kapt keeps no
     * nullability in the type argument of its {@code Continuation}: a result is then nullable
     * unless it falls under {@code @NullMarked}, whether the function declares {@code String} or
     * {@code String?}.
     *
     * @param method a suspend function
     * @param result its result type
     * @return whether a nullable annotation marks its result
     */
    static boolean isNullableSuspendResult(MethodElement method, ClassElement result) {
        // the annotations of its class say nothing of its result
        return KspSources.isKsp(method) ? isNullable(withoutClassAnnotations(method), result) : isNullableType(result);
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

    /**
     * @param type a type
     * @return whether a non-null annotation marks the type
     */
    static boolean isNonNullType(ClassElement type) {
        return hasNonNullAnnotation(type.getTypeAnnotationMetadata());
    }

    /**
     * @param element an element
     * @return whether the element is in the scope of a {@code @NullMarked}: of the element itself
     * and what encloses it, up to its package, the nearest that has a {@code @NullMarked} or a
     * {@code @NullUnmarked} decides
     */
    static boolean isNullMarked(Element element) {
        for (Element scope = element; scope != null; scope = enclosing(scope)) {
            // the annotations of a method include those of the class it is read from
            AnnotationMetadata annotationMetadata = scope instanceof MethodElement method
                    ? method.getMethodAnnotationMetadata() : scope.getAnnotationMetadata();
            if (hasNullUnmarked(annotationMetadata)) {
                return false;
            }
            if (hasNullMarked(annotationMetadata)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return what declares the element in its source: an inherited member is declared by the class
     * it is inherited from, whatever the class it is read from
     */
    private static @Nullable Element enclosing(Element element) {
        if (element instanceof ParameterElement parameter) {
            return parameter.getMethodElement();
        }
        if (element instanceof ClassElement type) {
            ClassElement outer = type.getEnclosingType().orElse(null);
            return outer != null ? outer : type.getPackage();
        }
        return element instanceof MemberElement member ? member.getDeclaringType() : null;
    }

    /**
     * @param at     the element that declares the type
     * @param type   its type, or that of the elements of the list that it is
     * @param nested whether the type is that of the elements of the list
     * @return whether the type is declared non-null, by an annotation or as it is in the scope of a
     * {@code @NullMarked}. A validation constraint does not declare it: it rejects a null that the
     * type allows
     */
    static boolean excludesNull(Element at, ClassElement type, boolean nested) {
        if (isNullableType(type) || !nested && isNullable(at.getAnnotationMetadata())) {
            return false;
        }
        return hasNonNullAnnotation(type.getTypeAnnotationMetadata(), false)
                || !nested && hasNonNullAnnotation(at.getAnnotationMetadata(), false)
                // whether the value of a type variable is nullable depends on its type argument
                || !(type instanceof GenericPlaceholderElement) && isNullMarked(at);
    }

    /**
     * @param type a type
     * @return the type itself, or the type that a type variable or a type argument stands for: KSP
     * gives every type argument, such as the enum of a list, as an element that only wraps its type
     */
    static ClassElement resolved(ClassElement type) {
        ClassElement resolved = type instanceof GenericElement generic ? generic.getResolved().orElse(type) : type;
        // a type variable is given such a type argument
        return resolved == type ? type : resolved(resolved);
    }

    private static boolean hasNullMarked(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.hasAnnotation(NULL_MARKED) || annotationMetadata.hasAnnotation(MICRONAUT_NULL_MARKED);
    }

    private static boolean hasNullUnmarked(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.hasAnnotation(NULL_UNMARKED) || annotationMetadata.hasAnnotation(MICRONAUT_NULL_UNMARKED);
    }

    private static boolean hasNonNullAnnotation(AnnotationMetadata annotationMetadata) {
        return hasNonNullAnnotation(annotationMetadata, true);
    }

    /**
     * @param constraints whether the {@code @NotNull} of Bean Validation is one
     */
    private static boolean hasNonNullAnnotation(AnnotationMetadata annotationMetadata, boolean constraints) {
        if (annotationMetadata.hasStereotype(AnnotationUtil.NON_NULL)) {
            return true;
        }
        for (String name : annotationMetadata.getAnnotationNames()) {
            boolean nonNull = name.endsWith(".NonNull") || name.endsWith(".NotNull") || name.endsWith(".Nonnull");
            if (nonNull && (constraints || !name.contains(".validation.constraints."))) {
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
        return type.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElseGet(() -> simpleName(type));
    }

    /**
     * @param type a type
     * @return its own simple name, without the names of the classes it is nested in, as
     * {@link Class#getSimpleName()} gives it to the runtime
     */
    static String simpleName(ClassElement type) {
        String name = type.getSimpleName();
        return name.substring(name.lastIndexOf('$') + 1);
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
