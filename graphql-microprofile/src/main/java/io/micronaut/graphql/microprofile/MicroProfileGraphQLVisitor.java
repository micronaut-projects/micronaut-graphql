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
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.order.Ordered;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Completes the mapping of a MicroProfile GraphQL {@code @GraphQLApi} before the annotation
 * processor of Micronaut GraphQL binds it:
 *
 * <ul>
 *     <li>names a query, a mutation or a subscription as MicroProfile GraphQL does: by its
 *     annotation, by {@code @Name}, or by the method's name without a {@code get} or {@code is}
 *     prefix for a query or a field, and without a {@code set} prefix for a mutation;</li>
 *     <li>makes a method with a {@code @Source} parameter a {@link Field} of the source's type,
 *     named the same way or by the name of {@code @Source}, and {@link Batched} if the
 *     parameter is a list of sources, as well as a root field if it is a {@code @Query} or a
 *     {@code @Mutation};</li>
 *     <li>fails the build for an annotation that Micronaut GraphQL does not support, rather than
 *     ignoring what it changes.</li>
 * </ul>
 *
 * <p>{@link MicroProfileModelVisitor} maps the model classes.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class MicroProfileGraphQLVisitor implements TypeElementVisitor<Object, Object> {

    private static final String PACKAGE = MicroProfileAnnotationMapper.PACKAGE;
    private static final String GRAPHQL_API = PACKAGE + "GraphQLApi";
    private static final String NAME = PACKAGE + "Name";
    private static final String SOURCE = PACKAGE + "Source";

    private static final Map<String, Class<? extends Annotation>> OPERATIONS = Map.of(
        PACKAGE + "Query", Query.class,
        PACKAGE + "Mutation", Mutation.class,
        "io.smallrye.graphql.api.Subscription", Subscription.class);

    private static final String DEFAULT_VALUE = PACKAGE + "DefaultValue";
    /**
     * The prefixes left out of the names of queries and fields, as of getters.
     */
    private static final List<String> GETTER_PREFIXES = List.of("get", "is");
    /**
     * The prefix left out of the names of mutations, as of setters.
     */
    private static final List<String> SETTER_PREFIXES = List.of("set");

    private static final Set<String> UNSUPPORTED = Set.of(
        PACKAGE + "DateFormat",
        PACKAGE + "NumberFormat");

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(GRAPHQL_API);
    }

    @Override
    public int getOrder() {
        // before the annotation processor of Micronaut GraphQL binds the methods: the visitors
        // with the highest order run first
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public VisitorKind getVisitorKind() {
        // in the aggregating processor, which javac then gives the classes annotated with the
        // @GraphQLApi of MicroProfile GraphQL, so that the processor of Micronaut GraphQL sees them
        return VisitorKind.AGGREGATING;
    }

    @Override
    public void visitMethod(MethodElement method, VisitorContext context) {
        if (!method.getOwningType().hasAnnotation(GRAPHQL_API)) {
            return;
        }
        if (unsupported(method, context)) {
            return;
        }
        if (method.hasAnnotation(DEFAULT_VALUE)) {
            context.fail("@DefaultValue of MicroProfile GraphQL is supported on the arguments of a method only", method);
            return;
        }
        for (ParameterElement parameter : method.getParameters()) {
            if (unsupported(parameter, context) || !defaultValue(parameter, context)) {
                return;
            }
        }
        for (Map.Entry<String, Class<? extends Annotation>> entry : OPERATIONS.entrySet()) {
            if (method.hasAnnotation(entry.getKey())) {
                // a query is named as a getter is, and a mutation as a setter is
                List<String> prefixes = entry.getValue() == Mutation.class ? SETTER_PREFIXES : GETTER_PREFIXES;
                String name = method.stringValue(entry.getKey()).filter(s -> !s.isEmpty())
                    .orElseGet(() -> name(method, prefixes));
                method.annotate(entry.getValue(), builder -> builder.value(name));
                if (entry.getValue() == Subscription.class) {
                    return;
                }
                break;
            }
        }
        for (ParameterElement parameter : method.getParameters()) {
            if (parameter.hasAnnotation(SOURCE)) {
                // a @Query or a @Mutation with a source is a root field too, which takes the source as an argument;
                // the field of the source's type is named as a getter is, even for a mutation
                if (!method.hasAnnotation(Field.class)) {
                    String name = parameter.stringValue(SOURCE, "name").filter(s -> !s.isEmpty())
                        .orElseGet(() -> name(method, GETTER_PREFIXES));
                    method.annotate(Field.class, builder -> builder.value(name));
                    if (parameter.getType().isAssignable(java.util.Collection.class)) {
                        // the sources of all the objects of the field, at once; the root field of a
                        // query or a mutation takes them as a list argument, and is not batched
                        method.annotate(Batched.class);
                    }
                }
                return;
            }
        }
    }

    /**
     * Gives an argument the default value of {@code @DefaultValue}, which MicroProfile GraphQL
     * reads as the value itself for a string, and as JSON otherwise, as a GraphQL value.
     *
     * @return whether the default value, if any, is supported
     */
    private static boolean defaultValue(ParameterElement parameter, VisitorContext context) {
        Optional<String> value = parameter.stringValue(DEFAULT_VALUE);
        if (value.isEmpty()) {
            return true;
        }
        String json = value.get().strip();
        String literal;
        ClassElement type = parameter.getType();
        if (type.isAssignable(CharSequence.class) || type.getName().equals("char") || type.isAssignable(Character.class)) {
            literal = quoted(value.get());
        } else if (type.isEnum() || json.matches("-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?|true|false|null")) {
            literal = json;
        } else {
            context.fail("@DefaultValue of MicroProfile GraphQL is supported for strings, numbers, booleans and enums", parameter);
            return false;
        }
        parameter.annotate(Argument.class, builder -> builder.member("defaultValue", literal));
        return true;
    }

    private static String quoted(String value) {
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> quoted.append("\\\"");
                case '\\' -> quoted.append("\\\\");
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                case '\t' -> quoted.append("\\t");
                default -> {
                    if (c < 0x20) {
                        quoted.append(String.format("\\u%04x", (int) c));
                    } else {
                        quoted.append(c);
                    }
                }
            }
        }
        return quoted.append('"').toString();
    }

    private static String name(MethodElement method, List<String> prefixes) {
        Optional<String> named = method.stringValue(NAME).filter(s -> !s.isEmpty());
        if (named.isPresent()) {
            return named.get();
        }
        String name = method.getName();
        for (String prefix : prefixes) {
            if (name.length() > prefix.length() && name.startsWith(prefix) && Character.isUpperCase(name.charAt(prefix.length()))) {
                return NameUtils.decapitalize(name.substring(prefix.length()));
            }
        }
        return name;
    }

    /**
     * Fails the build for an annotation of MicroProfile GraphQL that Micronaut GraphQL does not support.
     *
     * @return whether the element has one
     */
    static boolean unsupported(Element element, VisitorContext context) {
        for (String annotation : UNSUPPORTED) {
            if (element.hasAnnotation(annotation)) {
                context.fail("@" + NameUtils.getSimpleName(annotation) + " of MicroProfile GraphQL is not supported by Micronaut GraphQL", element);
                return true;
            }
        }
        return false;
    }
}
