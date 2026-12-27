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
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLInputDefault;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Completes the mapping of the model classes of MicroProfile GraphQL, before their bean
 * introspections are written, so that the runtime reads the same names as the schema:
 *
 * <ul>
 *     <li>names the object type and the input type of a model class apart: by {@code @Type} and
 *     {@code @Input}, else by {@code @Name}, else by the class name, with {@code Input}
 *     appended for the input type; {@code @Interface} and {@code @Enum} name an interface and an
 *     enum as {@code @Type} names an object type;</li>
 *     <li>names a property with {@code @Name} in the object type if the annotation is on its
 *     getter, in the input type if it is on its setter, and in both if it is on its field; a
 *     {@code @Query} with a name on its getter names it in the object type too, unless
 *     {@code @Name} does;</li>
 *     <li>leaves a property with {@code @Ignore} or {@code @JsonbTransient} out of the object type
 *     if the annotation is on its getter, out of the input type if it is on its setter, and out of
 *     both if it is on its field; with Micronaut Serialization, which maps them, so does the
 *     {@code @JsonIgnore} of Jackson;</li>
 *     <li>makes a property with {@code @DateFormat} or {@code @NumberFormat}, on its field, its
 *     accessors or their types, or else with {@code @JsonbDateFormat} or {@code @JsonbNumberFormat},
 *     or with Micronaut Serialization the {@code @JsonFormat} of Jackson, on its field or its
 *     accessors, a {@code String}, formatted and parsed with the pattern and the locale of the
 *     annotation;</li>
 *     <li>gives an input field with {@code @DefaultValue}, on its field, its setter or the
 *     parameter of its setter, or on its constructor parameter, the default value, which makes it
 *     nullable in the input type: a simple value, such as a number, an enum constant or a date, as
 *     {@code @Bindable(defaultValue = ...)}, and a JSON object or list as
 *     {@code @GraphQLInputDefault}; a {@code @NonNull}
 *     on the setter of such a property, which MicroProfile GraphQL applies to the input type only,
 *     where the default value makes the field nullable, is left out;</li>
 *     <li>fails the build for an annotation where MicroProfile GraphQL does not allow it, rather than
 *     ignoring what it changes.</li>
 * </ul>
 *
 * @since 6.0.0
 */
@Internal
public final class MicroProfileModelVisitor implements TypeElementVisitor<Object, Object> {

    /**
     * The end of the default name of an input type.
     */
    private static final String INPUT_SUFFIX = "Input";

    /**
     * The member of {@link GraphQLName} and {@link GraphQLIgnore} for the input type.
     */
    private static final String FOR_INPUT = "input";

    private static final String PACKAGE = MicroProfileAnnotationMapper.PACKAGE;
    private static final String GRAPHQL_API = PACKAGE + "GraphQLApi";
    private static final String NAME = PACKAGE + "Name";
    private static final String TYPE = PACKAGE + "Type";
    private static final String INTERFACE = PACKAGE + "Interface";
    private static final String ENUM = PACKAGE + "Enum";
    private static final String INPUT = PACKAGE + INPUT_SUFFIX;
    private static final String IGNORE = PACKAGE + "Ignore";
    private static final String QUERY = PACKAGE + "Query";
    private static final String DEFAULT_VALUE = PACKAGE + "DefaultValue";
    private static final String NON_NULL = PACKAGE + "NonNull";
    private static final String JSONB_PROPERTY = "jakarta.json.bind.annotation.JsonbProperty";
    private static final String JSONB_TRANSIENT = "jakarta.json.bind.annotation.JsonbTransient";
    private static final String JSON_FORMAT = "com.fasterxml.jackson.annotation.JsonFormat";
    private static final String JSON_IGNORE = "com.fasterxml.jackson.annotation.JsonIgnore";

    @Override
    public Set<String> getSupportedAnnotationNames() {
        // the classes of the model, which javac gives the processor for their annotations
        return Set.of(TYPE, INPUT, NAME, IGNORE, QUERY, DEFAULT_VALUE, IdTypes.ID, FormatMapping.DATE_FORMAT, FormatMapping.NUMBER_FORMAT,
            JSONB_PROPERTY, JSONB_TRANSIENT, FormatMapping.JSONB_DATE_FORMAT, FormatMapping.JSONB_NUMBER_FORMAT, JSON_FORMAT, JSON_IGNORE);
    }

    @Override
    public int getOrder() {
        // before the bean introspections are written, by a visitor of a lower order: the
        // visitors with the highest order run first
        return 0;
    }

    @Override
    public VisitorKind getVisitorKind() {
        // in the isolating processor, which writes the bean introspections
        return VisitorKind.ISOLATING;
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (element.hasAnnotation(GRAPHQL_API)) {
            // MicroProfileGraphQLVisitor maps it
            return;
        }
        map(element, false, context);
        for (Element member : element.getEnclosedElements(ElementQuery.ALL_FIELDS.includeHiddenElements())) {
            model(member, context);
        }
        for (Element member : element.getEnclosedElements(ElementQuery.ALL_METHODS)) {
            model(member, context);
        }
    }

    /**
     * Maps a model class: names its object type and its input type, and names and leaves out its
     * properties, as their annotations say. {@link MicroProfileGraphQLVisitor} maps the classes of
     * the model that the resolvers of a module use but another module compiled, which this visitor
     * does not see, so that the schema reads them as their own module's introspections do.
     *
     * @param element a class of the model
     * @param graphQL whether it is a model of a {@code @GraphQLApi} of the compilation
     * @param context the visitor context
     */
    static void map(ClassElement element, boolean graphQL, VisitorContext context) {
        if (element.hasAnnotation(TYPE) || element.hasAnnotation(INPUT) || element.hasAnnotation(NAME)) {
            // the annotation of the kind of type takes precedence over @Name
            String named = element.stringValue(NAME).filter(s -> !s.isEmpty()).orElse(null);
            String output = Stream.of(TYPE, INTERFACE, ENUM)
                .flatMap(annotation -> element.stringValue(annotation).filter(s -> !s.isEmpty()).stream())
                .findFirst()
                .orElse(named);
            String simple = simpleName(element);
            String defaultInput = simple.endsWith(INPUT_SUFFIX) ? simple : simple + INPUT_SUFFIX;
            String input = element.stringValue(INPUT).filter(s -> !s.isEmpty())
                .orElse(named != null ? named : defaultInput);
            element.removeAnnotation(GraphQLName.class);
            element.annotate(GraphQLName.class, builder -> {
                if (output != null) {
                    builder.value(output);
                }
                builder.member(FOR_INPUT, input);
            });
        }
        ParameterElement[] constructor = element.getPrimaryConstructor().map(MethodElement::getParameters)
            .orElse(new ParameterElement[0]);
        Set<String> constructed = new HashSet<>();
        for (ParameterElement parameter : constructor) {
            constructed.add(parameter.getName());
        }
        for (PropertyElement property : element.getBeanProperties()) {
            mapNames(property);
            mapIgnored(property);
            FormatMapping.map(property, constructor, graphQL, context);
            if (!constructed.contains(property.getName())) {
                defaultValue(property, context);
            }
        }
        for (ParameterElement parameter : constructor) {
            defaultValue(element, parameter, context);
        }
    }

    /**
     * Gives a property that a setter sets the default value of its {@code @DefaultValue}: on the
     * parameter of its setter, on its setter, or on its field, in that order.
     */
    private static void defaultValue(PropertyElement property, VisitorContext context) {
        Optional<MethodElement> setter = property.getWriteMethod();
        if (setter.isEmpty()) {
            // not an input field, unless a constructor parameter sets it
            return;
        }
        Optional<String> value = declaredDefaultValue(property);
        if (value.isEmpty()) {
            return;
        }
        // after FormatMapping, whose String scalar makes the default of a formatted value its text
        String literal = DefaultValueConverter.toGraphQLLiteral(value.get(), property, context);
        if (literal == null) {
            return;
        }
        Optional<? extends Element> field = property.getField();
        Element at = field.isPresent() ? field.get() : setter.get();
        annotateDefault(at, value.get(), literal, property);
        // as MicroProfile GraphQL reads it, @NonNull on a setter makes the field non-null in the
        // input type only, where the default value makes it nullable: it changes nothing, so that
        // it must not make the field of the object type non-null
        if (setter.get().hasDeclaredAnnotation(NON_NULL)) {
            setter.get().removeAnnotation(NON_NULL);
        }
    }

    /**
     * Gives a constructor parameter the default value of its {@code @DefaultValue}, or else of
     * that of the property of the same name, as a record component gives it.
     */
    private static void defaultValue(ClassElement type, ParameterElement parameter, VisitorContext context) {
        Optional<String> value = parameter.findDeclaredAnnotation(DEFAULT_VALUE).flatMap(annotation -> annotation.stringValue());
        if (value.isEmpty()) {
            value = type.getBeanProperties().stream()
                .filter(property -> property.getName().equals(parameter.getName()))
                .findFirst()
                .flatMap(MicroProfileModelVisitor::declaredDefaultValue);
        }
        if (value.isEmpty()) {
            return;
        }
        String literal = DefaultValueConverter.toGraphQLLiteral(value.get(), parameter, context);
        if (literal != null) {
            annotateDefault(parameter, value.get(), literal, parameter);
        }
    }

    /**
     * Gives an element of an input field its default value: a simple one, such as a number, an
     * enum constant or a date, as {@code @Bindable(defaultValue = ...)}, which Micronaut
     * Serialization reads too, and a JSON object or list as {@code @GraphQLInputDefault}, since
     * Micronaut Serialization converts the default of {@code @Bindable} when it builds the
     * deserializer of the class, and fails for a value that no converter reads. The element is
     * also given the {@code @DefaultValue} itself, as the runtime reads it, so that an explicit
     * null takes the default value, as MicroProfile GraphQL binds it.
     *
     * @param at      the field, setter or constructor parameter that carries the default value
     * @param raw     the value of {@code @DefaultValue}
     * @param literal the value as a constant GraphQL value
     * @param typed   the element whose type the value is of
     */
    private static void annotateDefault(Element at, String raw, String literal, TypedElement typed) {
        String bindable = DefaultValueConverter.toBindableValue(raw, literal, typed);
        if (bindable == null) {
            at.annotate(GraphQLInputDefault.class, builder -> builder.value(literal));
            return;
        }
        at.annotate(Bindable.class, builder -> builder.member("defaultValue", bindable));
        if (!at.hasDeclaredAnnotation(DEFAULT_VALUE)) {
            at.annotate(DEFAULT_VALUE, builder -> builder.value(raw));
        }
    }

    /**
     * @return the value of the {@code @DefaultValue} of a property: on the parameter of its
     * setter, on its setter, or on its field, in that order
     */
    private static Optional<String> declaredDefaultValue(PropertyElement property) {
        Optional<MethodElement> setter = property.getWriteMethod();
        return setter.filter(s -> s.getParameters().length == 1)
            .flatMap(s -> defaultValueOf(s.getParameters()[0]))
            .or(() -> setter.flatMap(MicroProfileModelVisitor::defaultValueOf))
            .or(() -> property.getField().flatMap(MicroProfileModelVisitor::defaultValueOf));
    }

    private static Optional<String> defaultValueOf(Element element) {
        return element.findDeclaredAnnotation(DEFAULT_VALUE).flatMap(annotation -> annotation.stringValue());
    }

    /**
     * Fails the build for an annotation of a model class where MicroProfile GraphQL does not allow
     * it: a {@code @DefaultValue} on a method of a model class but a setter, such as a getter, or
     * the accessor of a record component, which the component gives it.
     */
    private static void model(Element member, VisitorContext context) {
        if (!IdTypes.check(member, context)) {
            return;
        }
        if (member instanceof MethodElement method && method.hasDeclaredAnnotation(DEFAULT_VALUE)
            && !isSetter(method) && !method.getOwningType().isRecord()) {
            context.fail("@DefaultValue of MicroProfile GraphQL is supported on the arguments of a method, and on the field, the"
                + " setter or the parameter of the setter of an input type, not on the method " + method.getName(), member);
        }
    }

    private static boolean isSetter(MethodElement method) {
        String name = method.getName();
        return method.getParameters().length == 1 && name.length() > 3 && name.startsWith("set")
            && Character.isUpperCase(name.charAt(3));
    }

    /**
     * Names a property for the types its {@code @Name} names it in: for both if it is on its
     * field, for the object type if it is on its getter, and for the input type if it is on its
     * setter. A {@code @Query} with a name on its getter names it in the object type, as
     * MicroProfile GraphQL reads it, unless {@code @Name} is on the getter too. The names are put on one of its elements, as {@code @GraphQLName} for the object
     * type and {@code @GraphQLName(input = ...)} for the input type, so that the annotations of
     * its field and accessors are not merged.
     */
    private static void mapNames(PropertyElement property) {
        Optional<? extends Element> field = property.getField();
        Optional<? extends Element> getter = property.getReadMethod();
        Optional<? extends Element> setter = property.getWriteMethod();
        // as MicroProfile GraphQL reads it, @Query on a getter names the field, unless @Name does;
        // @JsonbProperty acts as a fallback on field/getter/setter
        Optional<String> onGetter = getter.flatMap(g -> declaredName(g)
            .or(() -> declaredValue(g, QUERY))
            .or(() -> declaredValue(g, JSONB_PROPERTY)));
        Optional<String> onSetter = setter.flatMap(s -> declaredName(s).or(() -> declaredValue(s, JSONB_PROPERTY)));
        Optional<String> onField = field.flatMap(f -> declaredName(f).or(() -> declaredValue(f, JSONB_PROPERTY)));
        if (onGetter.isEmpty() && onSetter.isEmpty() && onField.isEmpty()) {
            // nowhere: the property keeps its Java name in both types
            return;
        }
        if (onGetter.isEmpty() && onSetter.isEmpty()) {
            // @Name or @JsonbProperty on the field applies to both types
            return;
        }
        String output = onGetter.or(() -> onField).orElse(null);
        String input = onSetter.or(() -> onField).orElse(property.getName());
        field.ifPresent(f -> f.removeAnnotation(GraphQLName.class));
        getter.ifPresent(g -> g.removeAnnotation(GraphQLName.class));
        setter.ifPresent(s -> s.removeAnnotation(GraphQLName.class));
        annotated(property).annotate(GraphQLName.class, builder -> {
            if (output != null) {
                builder.value(output);
            }
            builder.member(FOR_INPUT, input);
        });
    }

    /**
     * @return the element of a property that has the annotations mapped from those of all its
     * elements: its field, or else its getter, or else its setter
     */
    private static Element annotated(PropertyElement property) {
        return property.getField().<Element>map(field -> field)
            .or(property::getReadMethod)
            .or(property::getWriteMethod)
            .orElseThrow();
    }

    private static Optional<String> declaredName(Element element) {
        return declaredValue(element, NAME);
    }

    private static Optional<String> declaredValue(Element element, String annotation) {
        return element.findDeclaredAnnotation(annotation).flatMap(value -> value.stringValue()).filter(s -> !s.isEmpty());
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
     * Gives a property {@code @GraphQLIgnore} for the types its {@code @Ignore}, its
     * {@code @JsonbTransient}, or with Micronaut Serialization its {@code @JsonIgnore}, leaves it
     * out of: on one of its elements, so that the annotations of its field and accessors are not
     * merged.
     */
    private static void mapIgnored(PropertyElement property) {
        Optional<? extends Element> field = property.getField();
        Optional<? extends Element> getter = property.getReadMethod();
        Optional<? extends Element> setter = property.getWriteMethod();
        boolean onField = field.map(MicroProfileModelVisitor::isIgnored).orElse(false);
        boolean input = onField || setter.map(MicroProfileModelVisitor::isIgnored).orElse(false);
        boolean output = onField || getter.map(MicroProfileModelVisitor::isIgnored).orElse(false);
        if (!input && !output) {
            return;
        }
        annotated(property).annotate(GraphQLIgnore.class, builder -> builder.member(FOR_INPUT, input).member("output", output));
    }

    private static boolean isIgnored(Element element) {
        // @JsonbTransient, which Micronaut Serialization maps, as it does the @JsonIgnore of Jackson, if it is there
        return element.hasDeclaredAnnotation(IGNORE) || element.hasDeclaredAnnotation(JSONB_TRANSIENT)
            || element.findDeclaredAnnotation(FormatMapping.SERDE_CONFIG).flatMap(config -> config.booleanValue("ignored")).orElse(false);
    }
}
