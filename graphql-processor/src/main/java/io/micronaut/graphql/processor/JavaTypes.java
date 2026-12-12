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
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;

/**
 * How the processor classifies Java types.
 *
 * @since 6.0.0
 */
final class JavaTypes {

    static final String OPTIONAL = "java.util.Optional";
    static final String INPUT_VALUE = "io.micronaut.graphql.binding.InputValue";
    static final String INTROSPECTED = "io.micronaut.core.annotation.Introspected";
    static final String BATCH_LOADER_ENVIRONMENT = "org.dataloader.BatchLoaderEnvironment";
    private static final String GRAPHQL_ANNOTATIONS = "io.micronaut.graphql.annotation.";
    /**
     * The {@code @Name} of MicroProfile GraphQL, by name: the processor does not depend on its API.
     */
    private static final String MICROPROFILE_NAME = "org.eclipse.microprofile.graphql.Name";

    /**
     * Whether the mappers of Micronaut GraphQL for MicroProfile map the annotations of the
     * compilation: they are with the processor, on the annotation processor path, when its
     * {@code NameMapper} can be loaded where this class is.
     */
    private static final boolean MICROPROFILE_MAPPED = isLoadable("io.micronaut.graphql.microprofile.NameMapper");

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
            "kotlin.coroutines.Continuation");

    /**
     * Parameter types a batch method may take besides its source list.
     */
    private static final Set<String> BATCH_ENVIRONMENT = Set.of(
            "io.micronaut.graphql.GraphQLRequest",
            "java.util.Locale",
            "org.dataloader.BatchLoaderEnvironment",
            "kotlin.coroutines.Continuation");

    private static final String HTTP_REQUEST = "io.micronaut.http.HttpRequest";

    private JavaTypes() {
    }

    static boolean isSingle(ClassElement type) {
        return SINGLE.contains(type.getName());
    }

    static boolean isMulti(ClassElement type) {
        return MULTI.contains(type.getName()) || type.isAssignable("org.reactivestreams.Publisher") && !isSingle(type);
    }

    static boolean isMap(ClassElement type) {
        return type.isAssignable("java.util.Map");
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
     * @param type a sealed type
     * @return its concrete permitted subtypes, found through any sealed interfaces and abstract
     * classes between them
     */
    static List<ClassElement> concreteSubtypes(ClassElement type) {
        List<ClassElement> subtypes = new ArrayList<>();
        concreteSubtypes(type, subtypes);
        return subtypes;
    }

    private static void concreteSubtypes(ClassElement type, List<ClassElement> subtypes) {
        for (ClassElement subtype : type.getPermittedSubclasses()) {
            if (subtype.isInterface() || subtype.isAbstract()) {
                concreteSubtypes(subtype, subtypes);
            } else {
                subtypes.add(subtype);
            }
        }
    }

    /**
     * @param type a class
     * @return its name with its type arguments, such as {@code test.Box<test.Book>}, which tells
     * the GraphQL types of two uses of a generic class apart
     */
    static String describe(ClassElement type) {
        return describe(type, 0);
    }

    private static String describe(ClassElement type, int depth) {
        Map<String, ClassElement> arguments = type.getTypeArguments();
        // a recursive bound, such as T extends Comparable<T>, is not followed far
        if (arguments.isEmpty() || depth > 3) {
            return type.getName();
        }
        StringJoiner joiner = new StringJoiner(", ", type.getName() + "<", ">");
        arguments.values().forEach(argument -> joiner.add(describe(argument, depth + 1)));
        return joiner.toString();
    }

    /**
     * The bean properties of a class, each with the GraphQL annotations of the primary constructor's
     * parameter of the same name. Kotlin puts an annotation that a parameter may have, such as
     * {@code @GraphQLId} on a {@code val} of a data class, on the constructor parameter only, where
     * the annotations of the property would otherwise miss it.
     *
     * @param type a class
     * @return its bean properties
     */
    static List<PropertyElement> beanProperties(ClassElement type) {
        List<PropertyElement> properties = type.getBeanProperties();
        Map<String, ParameterElement> parameters = new HashMap<>();
        type.getPrimaryConstructor().ifPresent(constructor -> {
            for (ParameterElement parameter : constructor.getParameters()) {
                parameters.put(parameter.getName(), parameter);
            }
        });
        if (parameters.isEmpty()) {
            return properties;
        }
        for (PropertyElement property : properties) {
            ParameterElement parameter = parameters.get(property.getName());
            if (parameter == null) {
                continue;
            }
            for (String annotation : parameter.getAnnotationNames()) {
                if (annotation.startsWith(GRAPHQL_ANNOTATIONS) && !property.hasAnnotation(annotation)) {
                    parameter.findAnnotation(annotation).ifPresent(property::annotate);
                }
            }
        }
        return properties;
    }

    /**
     * @param type a class
     * @param name the name of one of its properties or record components
     * @return whether the property is left out of the input type of the class
     */
    static boolean isIgnored(ClassElement type, String name) {
        // @GraphQLIgnore cannot target a constructor parameter, so the properties themselves have it
        for (PropertyElement property : type.getBeanProperties()) {
            if (property.getName().equals(name)) {
                return isIgnoredInput(property);
            }
        }
        return false;
    }

    /**
     * @param property a property
     * @return whether {@code @GraphQLIgnore} leaves it out of the input type of its class
     */
    static boolean isIgnoredInput(Element property) {
        return property.hasAnnotation(GraphQLIgnore.class) && property.booleanValue(GraphQLIgnore.class, "input").orElse(true);
    }

    /**
     * @param property a property
     * @return whether {@code @GraphQLIgnore} leaves it out of the object type of its class
     */
    static boolean isIgnoredOutput(Element property) {
        return property.hasAnnotation(GraphQLIgnore.class) && property.booleanValue(GraphQLIgnore.class, "output").orElse(true);
    }

    /**
     * @param type a class used as an input type
     * @return the name of its input type: {@code @GraphQLName(input = ...)}, or else its GraphQL
     * name with {@code Input} appended, unless the name already ends with {@code Input}
     */
    static String inputName(ClassElement type) {
        return type.stringValue(GraphQLName.class, "input").filter(s -> !s.isEmpty()).orElseGet(() -> {
            String name = graphQLName(type);
            return name.endsWith("Input") ? name : name + "Input";
        });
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
     * @return the type of its elements
     */
    static ClassElement elementType(ClassElement type) {
        if (type.isArray()) {
            return type.fromArray();
        }
        return type.getFirstTypeArgument().orElse(ClassElement.of(Object.class));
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
     * @return whether a non-null annotation marks the element or its type
     */
    static boolean isNonNull(Element element, ClassElement type) {
        return isNonNull(element.getAnnotationMetadata()) || isNonNull(type.getTypeAnnotationMetadata());
    }

    /**
     * @param type a type
     * @return whether a non-null annotation marks the type
     */
    static boolean isNonNullType(ClassElement type) {
        return isNonNull(type.getTypeAnnotationMetadata());
    }

    private static boolean isNonNull(AnnotationMetadata annotationMetadata) {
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
        return type.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElseGet(() -> simpleName(type));
    }

    /**
     * @param type a type
     * @return its simple name as {@link Class#getSimpleName()} gives it at runtime: without the
     * names of the classes that enclose a nested class
     */
    private static String simpleName(ClassElement type) {
        String name = type.getSimpleName();
        if (type.isInner()) {
            int nested = name.lastIndexOf('$');
            if (nested >= 0) {
                return name.substring(nested + 1);
            }
        }
        return name;
    }

    /**
     * The GraphQL name of a parameter, a property or an enum constant: its {@link GraphQLName},
     * else its Java name. When the mappers of MicroProfile GraphQL are with the processor, its
     * {@code @Name} takes precedence.
     *
     * <p>Micronaut GraphQL for MicroProfile maps both {@code @Name} and the {@code @JsonbProperty}
     * of JSON-B onto {@link GraphQLName}, and the annotation metadata keeps the value of the one
     * the element declares first. MicroProfile GraphQL gives {@code @Name} the precedence, as its
     * visitor does for the classes of the compilation: so does this, for the classes of the
     * classpath, which the visitor does not see. Without the mappers, {@code @Name} names nothing,
     * since the runtime does not read it either: an element with a {@link GraphQLName} and a
     * {@code @Name} is named by its {@link GraphQLName}.</p>
     *
     * @param element a parameter, a property or an enum constant
     * @param name    its Java name
     * @return its GraphQL name
     */
    static String graphQLName(Element element, String name) {
        Optional<String> graphQLName = element.stringValue(GraphQLName.class).filter(s -> !s.isEmpty());
        if (MICROPROFILE_MAPPED) {
            graphQLName = element.stringValue(MICROPROFILE_NAME).filter(s -> !s.isEmpty()).or(() -> element.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()));
        }
        return graphQLName.orElse(name);
    }

    private static boolean isLoadable(String className) {
        try {
            Class.forName(className, false, JavaTypes.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }
}
