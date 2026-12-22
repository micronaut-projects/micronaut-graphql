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

import graphql.language.InputValueDefinition;
import graphql.language.Node;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reports the access annotations of the classes that input types are bound to. A rule is checked
 * when a resolver method is called, or when a property is read for a field of the output, but not
 * when an input object is built, so the author of such an annotation would think that it protects
 * the input.
 *
 * <p>An annotation that has no effect at all fails the build. It gives a warning instead when the
 * class, or the supertype that has the annotation, is also read as output, as the rule is checked
 * there, or when the processor cannot know that: a class of another module may be an output type
 * elsewhere, and a resolver method that is declared to return any object, a map or an interface may
 * return the class. An annotation that permits everyone gives a warning at most: it has no effect
 * either, but what it says is true of the input.</p>
 *
 * <p>Which classes are output types is known once every resolver method was checked, so nothing is
 * reported before {@link #report}.</p>
 *
 * @since 6.0.0
 */
final class InputAccessCheck {

    private final VisitorContext context;
    private final Problems problems;
    private final List<InputAccess> found;
    private final List<OutputUse> outputs;

    /**
     * @param context  the visitor context
     * @param problems where the annotations are reported
     */
    InputAccessCheck(VisitorContext context, Problems problems) {
        this(context, problems, List.of(), List.of());
    }

    private InputAccessCheck(VisitorContext context, Problems problems, List<InputAccess> found, List<OutputUse> outputs) {
        this.context = context;
        this.problems = problems;
        this.found = new ArrayList<>(found);
        this.outputs = new ArrayList<>(outputs);
    }

    /**
     * @return a copy that a check which may be undone adds types to
     */
    InputAccessCheck copy() {
        return new InputAccessCheck(context, problems, found, outputs);
    }

    /**
     * @param type a class that values of an object type of the schema have
     */
    void addOutputType(ClassElement type) {
        outputs.add(new OutputUse(type, ""));
    }

    /**
     * @param type     a class that values of an object type of the schema have
     * @param property the name in Java of a property of it that is read for a field
     */
    void addOutputProperty(ClassElement type, String property) {
        outputs.add(new OutputUse(type, member(property)));
    }

    /**
     * @param typeName an input type
     * @param type     the class that it is bound to
     */
    void addInputType(String typeName, ClassElement type) {
        if (JavaTypes.hasAccessAnnotation(type)) {
            List<ClassElement> annotated = JavaTypes.hierarchy(type).stream().filter(JavaTypes::hasAccessAnnotation).toList();
            found.add(new InputAccess(type.getName(), "type " + typeName, type, null, annotated,
                    annotated.stream().map(ClassElement::getName).collect(Collectors.toSet())));
        }
    }

    /**
     * @param typeName an input type
     * @param type     the class that it is bound to
     * @param target   the constructor parameter or the property of the class that the field sets
     * @param field    a field of the input type
     */
    void addInputField(String typeName, ClassElement type, Element target, InputValueDefinition field) {
        String input = "field " + typeName + "." + field.getName();
        PropertyElement property = property(type, target.getName());
        if (property != null && JavaTypes.hasAccessAnnotation(property)) {
            List<ClassElement> annotated = annotatedTypes(type, property);
            found.add(new InputAccess("The property " + property.getName() + " of " + type.getName(), input, property, field, annotated,
                    annotated.stream().map(declaring -> declaring.getName() + member(property.getName())).collect(Collectors.toSet())));
            return;
        }
        // the rule of a property is not read from a parameter, so its annotation has no effect on output either
        if (target instanceof ParameterElement parameter) {
            addParameter("The constructor parameter ", input, type, parameter, field);
        } else if (property != null) {
            property.getWriteMethod().map(MethodElement::getParameters).filter(parameters -> parameters.length == 1)
                    .ifPresent(parameters -> addParameter("The setter parameter ", input, type, parameters[0], field));
        }
    }

    private void addParameter(String kind, String input, ClassElement type, ParameterElement parameter, InputValueDefinition field) {
        if (JavaTypes.hasAccessAnnotation(parameter)) {
            found.add(new InputAccess(kind + parameter.getName() + " of " + type.getName(), input, parameter, field, List.of(type), Set.of()));
        }
    }

    /**
     * Reports the annotations, once every input and output type of the module was added.
     *
     * @param untyped whether an output type can have values of a class that is not known
     */
    void report(boolean untyped) {
        Set<String> read = found.isEmpty() ? Set.of() : readTypes();
        for (InputAccess access : found) {
            boolean restricts = JavaTypes.restrictsAccess(access.element());
            if (!Collections.disjoint(read, access.outputs())) {
                if (restricts) {
                    problems.warn(access.message(": it is checked only when the class is read as output"), access.element(), access.field());
                }
            } else if (!restricts || isUnknown(access, untyped)) {
                problems.warn(access.message(""), access.element(), access.field());
            } else {
                problems.fail(access.message(""), access.element(), access.field());
            }
        }
    }

    /**
     * @return the classes of the output types and their supertypes, and the properties that are
     * read of each
     */
    private Set<String> readTypes() {
        Set<String> read = new HashSet<>();
        for (OutputUse output : outputs) {
            for (ClassElement type : JavaTypes.hierarchy(output.type())) {
                read.add(type.getName() + output.member());
            }
        }
        return read;
    }

    /**
     * @return whether an annotation that applies to no output type of the module may apply to one
     * that the processor does not know
     */
    private boolean isUnknown(InputAccess access, boolean untyped) {
        return untyped && !access.outputs().isEmpty() || !access.annotated().stream().allMatch(this::isSource);
    }

    /**
     * @return whether the module declares the class, so that no module it depends on uses it
     */
    private boolean isSource(ClassElement type) {
        return switch (context.getLanguage()) {
            case JAVA -> JavacClasses.isFromSource(type.getNativeType(), context);
            case KOTLIN -> KspSources.isFromSource(type);
            case GROOVY -> GroovyClasses.isFromSource(type.getNativeType());
            default -> false;
        };
    }

    private static @Nullable PropertyElement property(ClassElement type, String name) {
        return JavaTypes.beanProperties(type).stream().filter(property -> property.getName().equals(name)).findFirst().orElse(null);
    }

    /**
     * @return the types that an annotated property has its annotation from: the one that declares
     * the property, and those whose getter has an annotation, which the class inherits
     */
    private static List<ClassElement> annotatedTypes(ClassElement type, PropertyElement property) {
        String declaring = property.getDeclaringType().getName();
        String getter = property.getReadMethod().map(MethodElement::getName).orElse(property.getName());
        ElementQuery<MethodElement> annotatedGetters = ElementQuery.ALL_METHODS.onlyDeclared().named(getter)
                .filter(JavaTypes::hasAccessAnnotation);
        return JavaTypes.hierarchy(type).stream()
                .filter(candidate -> candidate.getName().equals(declaring) || !candidate.getEnclosedElements(annotatedGetters).isEmpty())
                .toList();
    }

    private static String member(String property) {
        return "#" + property;
    }

    /**
     * A class that is read as output.
     *
     * @param type   the class
     * @param member the property of it that is read, or nothing for the class itself
     */
    private record OutputUse(ClassElement type, String member) {
    }

    /**
     * An access annotation of a class that an input type is bound to.
     *
     * @param what      what the message calls the element that has it
     * @param input     what the message calls the part of the input type that the element is bound to
     * @param element   the element that has it
     * @param field     the field of the input type, or {@code null} if the class has the annotation
     * @param annotated the types that the class has the annotation from
     * @param outputs   the output types, or their properties, that the annotation applies to
     */
    private record InputAccess(String what, String input, Element element, @Nullable Node<?> field, List<ClassElement> annotated,
                               Set<String> outputs) {

        private String message(String effect) {
            return what + " has an access annotation, which has no effect on the input " + input + effect
                    + ". Annotate the resolver method that takes the input, or check the value there";
        }
    }
}
