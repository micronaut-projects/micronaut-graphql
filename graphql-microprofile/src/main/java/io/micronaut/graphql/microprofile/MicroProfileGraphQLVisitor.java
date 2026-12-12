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
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Completes the mapping of a MicroProfile GraphQL {@code @GraphQLApi}, and of its model classes,
 * before the annotation processor of Micronaut GraphQL binds them:
 *
 * <ul>
 *     <li>names a query, a mutation or a subscription as MicroProfile GraphQL does: by its
 *     annotation, by {@code @Name}, by the {@code @JsonbProperty} of JSON-B, or by the method's
 *     name without a {@code get}, {@code set} or {@code is} prefix;</li>
 *     <li>makes a method with a {@code @Source} parameter a {@link Field} of the source's type,
 *     named the same way or by the name of {@code @Source}, and {@link Batched} if the
 *     parameter is a list of sources, as well as a root field if it is a {@code @Query} or a
 *     {@code @Mutation};</li>
 *     <li>names the object type and the input type of a model class apart: by {@code @Type} and
 *     {@code @Input}, else by {@code @Name}, else by the class name, without the names of the
 *     classes that enclose a nested class, with {@code Input} appended for the input type;</li>
 *     <li>leaves a property with {@code @Ignore}, or the {@code @JsonbTransient} of JSON-B, out
 *     of the object type if the annotation is on its getter, out of the input type if it is on
 *     its setter, and out of both if it is on its field;</li>
 *     <li>fails the build for an annotation that Micronaut GraphQL does not support, rather than
 *     ignoring what it changes.</li>
 * </ul>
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
    private static final List<String> PREFIXES = List.of("get", "set", "is");
    private static final String TYPE = PACKAGE + "Type";
    private static final String INPUT = PACKAGE + "Input";
    private static final String IGNORE = PACKAGE + "Ignore";
    private static final String JSONB_TRANSIENT = JsonbTransientMapper.KEPT;

    private static final Set<String> UNSUPPORTED = Set.of(
        PACKAGE + "DateFormat",
        PACKAGE + "NumberFormat");

    @Override
    public Set<String> getSupportedAnnotationNames() {
        // the classes of the model too, which javac gives the processor for their annotations
        return Set.of(GRAPHQL_API, TYPE, INPUT, NAME, IGNORE, DEFAULT_VALUE, PACKAGE + "DateFormat", PACKAGE + "NumberFormat",
            "jakarta.json.bind.annotation.JsonbProperty", "jakarta.json.bind.annotation.JsonbTransient");
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (element.hasAnnotation(GRAPHQL_API)) {
            return;
        }
        if (element.hasAnnotation(TYPE) || element.hasAnnotation(INPUT) || element.hasAnnotation(NAME)) {
            // the name of the object type is mapped from @Type or @Name, for the runtime to read too
            String named = element.stringValue(NAME).filter(s -> !s.isEmpty()).orElse(null);
            String input = element.stringValue(INPUT).filter(s -> !s.isEmpty())
                .orElse(named != null ? named : simpleName(element) + "Input");
            element.annotate(GraphQLName.class, builder -> builder.member("input", input));
        }
        for (PropertyElement property : element.getBeanProperties()) {
            ignore(property);
        }
        for (Element member : element.getEnclosedElements(ElementQuery.ALL_FIELDS.includeHiddenElements())) {
            model(member, context);
        }
        for (Element member : element.getEnclosedElements(ElementQuery.ALL_METHODS)) {
            model(member, context);
        }
    }

    /**
     * @param type a class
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
     * Fails the build for an annotation of a model class that Micronaut GraphQL does not support.
     */
    private static void model(Element member, VisitorContext context) {
        if (unsupported(member, context)) {
            return;
        }
        if (member.hasAnnotation(DEFAULT_VALUE)) {
            context.fail("@DefaultValue of MicroProfile GraphQL is supported on the arguments of a method only, not on the"
                + " fields of an input type", member);
        }
    }

    /**
     * Gives a property {@code @GraphQLIgnore} for the types its {@code @Ignore} leaves it out of: on
     * one of its elements, so that the annotations of its field and accessors are not merged.
     */
    private static void ignore(PropertyElement property) {
        Optional<? extends Element> field = property.getField();
        Optional<? extends Element> getter = property.getReadMethod();
        Optional<? extends Element> setter = property.getWriteMethod();
        boolean onField = field.map(MicroProfileGraphQLVisitor::ignored).orElse(false);
        boolean input = onField || setter.map(MicroProfileGraphQLVisitor::ignored).orElse(false);
        boolean output = onField || getter.map(MicroProfileGraphQLVisitor::ignored).orElse(false);
        if (!input && !output) {
            return;
        }
        Element at = field.isPresent() ? field.get() : getter.isPresent() ? getter.get() : setter.orElseThrow();
        at.annotate(GraphQLIgnore.class, builder -> builder.member("input", input).member("output", output));
    }

    private static boolean ignored(Element element) {
        return element.hasDeclaredAnnotation(IGNORE) || element.hasDeclaredAnnotation(JSONB_TRANSIENT);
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
        // as NamePrecedenceVisitor did in the isolating processor, if that saw the class
        NamePrecedenceVisitor.preferName(method);
        if (method.hasAnnotation(DEFAULT_VALUE)) {
            context.fail("@DefaultValue of MicroProfile GraphQL is supported on the arguments of a method only", method);
            return;
        }
        for (ParameterElement parameter : method.getParameters()) {
            if (unsupported(parameter, context) || !defaultValue(parameter, context)) {
                return;
            }
        }
        boolean operation = false;
        for (Map.Entry<String, Class<? extends Annotation>> entry : OPERATIONS.entrySet()) {
            if (method.hasAnnotation(entry.getKey())) {
                String name = method.stringValue(entry.getKey()).filter(s -> !s.isEmpty())
                    .orElseGet(() -> name(method));
                method.annotate(entry.getValue(), builder -> builder.value(name));
                operation = entry.getValue() != Subscription.class;
                if (!operation) {
                    return;
                }
                break;
            }
        }
        for (ParameterElement parameter : method.getParameters()) {
            if (parameter.hasAnnotation(SOURCE)) {
                // a @Query or a @Mutation with a source is a root field too, which takes the source as an argument
                if (!method.hasAnnotation(Field.class)) {
                    String name = parameter.stringValue(SOURCE, "name").filter(s -> !s.isEmpty())
                        .orElseGet(() -> name(method));
                    method.annotate(Field.class, builder -> builder.value(name));
                    if (!operation && parameter.getType().isAssignable(java.util.Collection.class)) {
                        // the sources of all the objects of the field, at once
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

    private static String name(MethodElement method) {
        // as @Name, or else @JsonbProperty of JSON-B, maps it
        Optional<String> named = method.stringValue(GraphQLName.class).filter(s -> !s.isEmpty());
        if (named.isPresent()) {
            return named.get();
        }
        String name = method.getName();
        for (String prefix : PREFIXES) {
            if (name.length() > prefix.length() && name.startsWith(prefix) && Character.isUpperCase(name.charAt(prefix.length()))) {
                return NameUtils.decapitalize(name.substring(prefix.length()));
            }
        }
        return name;
    }

    private static boolean unsupported(Element element, VisitorContext context) {
        for (String annotation : UNSUPPORTED) {
            if (element.hasAnnotation(annotation)) {
                context.fail("@" + NameUtils.getSimpleName(annotation) + " of MicroProfile GraphQL is not supported by Micronaut GraphQL", element);
                return true;
            }
        }
        return false;
    }
}
