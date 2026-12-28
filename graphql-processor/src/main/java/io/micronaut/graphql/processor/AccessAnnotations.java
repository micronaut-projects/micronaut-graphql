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
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.expressions.EvaluatedExpressionReference;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Checks that the access annotations of resolver methods, types and properties are ones that the
 * rules of a field can be read from, and that a resolver method is not left without one that it
 * does not inherit.
 *
 * @since 6.0.0
 */
final class AccessAnnotations {

    private AccessAnnotations() {
    }

    /**
     * @param what   what the message calls the type or property
     * @param access its annotations
     * @return why no rule can be read from its access annotations, or {@code null} if one can, or
     * it has none
     */
    static @Nullable String problem(String what, AnnotationMetadata access) {
        if (hasExpression(access)) {
            return what + " has a @Secured rule that is an expression, which the rules of a property do not support."
                    + " Use roles, isAuthenticated(), isAnonymous() or denyAll()";
        }
        if (isMixed(access)) {
            return what + " has both @RolesAllowed and @Secured with rules of its own, which cannot be combined. Use one of them";
        }
        return null;
    }

    /**
     * @param property a property, or a component of a record
     * @return the annotations that decide its access: those of its accessors and field, if one of
     * them declares an access annotation, and otherwise those that they inherit too
     */
    static AnnotationMetadata deciding(ReadableProperties.Property property) {
        AnnotationMetadata own = own(property);
        return JavaTypes.hasAccessAnnotation(own) ? own : property.element();
    }

    /**
     * @return the annotations that the accessors and the field of a property declare
     */
    private static AnnotationMetadata own(ReadableProperties.Property property) {
        return new AnnotationMetadataHierarchy(property.members()
                // the first call leaves out the annotations of the class, the second one those that a method inherits
                .map(member -> member.getDeclaredMetadata().getDeclaredMetadata())
                .toArray(AnnotationMetadata[]::new));
    }

    /**
     * Finds an access annotation that restricts a property in its source, but that neither its
     * accessor nor its field has: one of a record component, or of a Kotlin property that kapt
     * compiles. Groovy and KSP give the property such an annotation, and so may the introspection of a
     * class from a library, whose source is not known.
     *
     * @param property a property that a field is read from
     * @param context  the visitor context
     * @return whether the accessor needs an access annotation
     */
    static boolean isMissingOnAccessor(ReadableProperties.Property property, VisitorContext context) {
        if (context.getLanguage() != VisitorContext.Language.JAVA || JavaTypes.hasAccessAnnotation(own(property))) {
            return false;
        }
        ClassElement type = property.element().getDeclaringType();
        JavaSource source = JavaSource.of(type, context);
        if (source == null) {
            return false;
        }
        if (type.isRecord()) {
            return isParameterRestricted(type, property.name()) || source.isComponentRestricted(property.name());
        }
        return KaptStubs.isKotlin(type.getNativeType())
                && (isParameterRestricted(type, property.name()) || isStubRestricted(type, property.element()));
    }

    /**
     * @param property   a property whose accessor needs an access annotation
     * @param coordinate the field that is read from it
     * @return what the build fails with
     */
    static String missingOnAccessor(ReadableProperties.Property property, String coordinate) {
        ClassElement type = property.element().getDeclaringType();
        return type.isRecord()
                ? "The component " + property.name() + missingOn("accessor", type, coordinate) + "the accessor method " + property.name() + "()"
                : "The property " + property.name() + missingOn("getter", type, coordinate) + "the getter, as @get:RolesAllowed";
    }

    private static String missingOn(String accessor, ClassElement type, String coordinate) {
        return " of " + type.getName() + " has an access annotation that the " + accessor + " does not have, so it has no effect on"
                + " the field " + coordinate + ". Put an access annotation on ";
    }

    /**
     * @return whether an access annotation restricts a constructor parameter of the name
     */
    private static boolean isParameterRestricted(ClassElement type, String name) {
        return type.getEnclosedElements(ElementQuery.CONSTRUCTORS).stream()
                .flatMap(constructor -> Stream.of(constructor.getParameters()))
                .anyMatch(parameter -> parameter.getName().equals(name) && isRestricted(parameter));
    }

    /**
     * @return whether an access annotation restricts the method that a stub of kapt has for the
     * annotations of a property
     */
    private static boolean isStubRestricted(ClassElement type, MemberElement property) {
        return property instanceof PropertyElement element && element.getReadMethod()
                .map(getter -> ElementQuery.ALL_METHODS.onlyDeclared().named(getter.getName() + "$annotations"))
                .stream()
                .flatMap(query -> type.getEnclosedElements(query).stream())
                .anyMatch(method -> isRestricted(method.getMethodAnnotationMetadata()));
    }

    private static boolean isRestricted(AnnotationMetadata access) {
        return JavaTypes.hasAccessAnnotation(access) && JavaTypes.restrictsAccess(access);
    }

    /**
     * @param method a resolver method
     * @return the annotations that decide who may read its field, as the runtime takes them: those of
     * the method, if one of them is an access annotation, and otherwise those of its bean, both with
     * the ones that they inherit
     */
    static AnnotationMetadata deciding(MethodElement method) {
        AnnotationMetadata own = method.getMethodAnnotationMetadata();
        return JavaTypes.hasAccessAnnotation(own) ? own : method.getOwningType();
    }

    /**
     * @param method a resolver method, whose access annotations were checked
     * @return the access annotation that decides who may read its field, its own or else that of its
     * bean, as {@code @Secured["ADMIN"]}, or {@code null} if it has none
     */
    static @Nullable String rule(MethodElement method) {
        AnnotationMetadata access = deciding(method);
        for (String annotation : JavaTypes.ACCESS_ANNOTATIONS) {
            if (access.hasStereotype(annotation)) {
                boolean hasValues = annotation.equals(JavaTypes.SECURED) || annotation.equals(JavaTypes.ROLES_ALLOWED);
                return "@" + NameUtils.getSimpleName(annotation) + (hasValues ? values(access.stringValues(annotation)) : "");
            }
        }
        return null;
    }

    private static String values(String[] values) {
        return Stream.of(values).map(LineText::quote).collect(Collectors.joining(", ", "[", "]"));
    }

    static boolean isMixed(AnnotationMetadata metadata) {
        if (!metadata.hasStereotype(JavaTypes.ROLES_ALLOWED) || !metadata.hasStereotype(JavaTypes.SECURED)) {
            return false;
        }
        Set<String> rules = new LinkedHashSet<>(Arrays.asList(metadata.stringValues(JavaTypes.SECURED)));
        Set<String> roles = new LinkedHashSet<>(Arrays.asList(metadata.stringValues(JavaTypes.ROLES_ALLOWED)));
        return !rules.equals(roles);
    }

    static boolean hasExpression(AnnotationMetadata metadata) {
        AnnotationValue<Annotation> secured = metadata.getAnnotation(JavaTypes.SECURED);
        if (secured == null) {
            return false;
        }
        for (Object value : secured.getValues().values()) {
            if (containsExpression(value)) {
                return true;
            }
        }
        for (String rule : metadata.stringValues(JavaTypes.SECURED)) {
            if (rule.contains("#{")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsExpression(@Nullable Object value) {
        if (value instanceof EvaluatedExpressionReference) {
            return true;
        }
        if (value instanceof Object[] array) {
            for (Object element : array) {
                if (containsExpression(element)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Finds an access annotation that restricts a method that a resolver method overrides, or a
     * superclass or an interface of its bean, and does not apply to the resolver method: Micronaut
     * gives a method and a class only the annotations of their supertypes that are
     * {@link java.lang.annotation.Inherited}, as {@code @Secured} is, and the Jakarta annotations are
     * not, unless Micronaut Security maps them to {@code @Secured}.
     * <p>An access annotation of the resolver method takes the place of any other, and one of its
     * bean, or of an overridden method, that of one of a superclass or an interface.</p>
     *
     * @param method a resolver method
     * @return why the method needs an access annotation, or {@code null} if it does not
     */
    static @Nullable String notInherited(MethodElement method) {
        if (JavaTypes.hasAccessAnnotation(method.getDeclaredMethodAnnotationMetadata())) {
            return null;
        }
        AnnotationMetadata applied = method.getMethodAnnotationMetadata();
        boolean decided = JavaTypes.hasAccessAnnotation(applied);
        for (MethodElement overridden : method.getOverriddenMethods()) {
            AnnotationMetadata access = overridden.getMethodAnnotationMetadata();
            if (isLost(access, applied)) {
                return "The access annotation of " + overridden.getDeclaringType().getName() + "." + overridden.getName()
                        + ", which the resolver method overrides, does not apply to it, as the annotation is not inherited."
                        + " Put an access annotation on the resolver method";
            }
            decided |= JavaTypes.hasAccessAnnotation(access);
        }
        ClassElement bean = method.getOwningType();
        if (decided || JavaTypes.hasAccessAnnotation(bean.getDeclaredMetadata())) {
            return null;
        }
        for (ClassElement type : JavaTypes.hierarchy(bean)) {
            if (isLost(type, bean)) {
                return "The access annotation of " + type.getName() + ", which " + bean.getName() + " extends or implements,"
                        + " does not apply to the resolver method, as the annotation is not inherited."
                        + " Put an access annotation on the class or on the method";
            }
        }
        return null;
    }

    /**
     * Whether {@link #notInherited} can tell. In a stub of kapt, javac takes a method of a Kotlin
     * class for no override of one that Kotlin overrides through a bridge method, such as one with a
     * type variable for a primitive. The startup of the application finds the bridge method.
     *
     * @param method  a resolver method
     * @param context the visitor context
     * @return whether no supertype of the bean has a restricted method that the resolver method may
     * override
     */
    static boolean isDecided(MethodElement method, VisitorContext context) {
        ClassElement bean = method.getOwningType();
        if (context.getLanguage() != VisitorContext.Language.JAVA || !KaptStubs.isKotlin(bean.getNativeType())
                || JavaTypes.hasAccessAnnotation(method.getDeclaredMethodAnnotationMetadata())) {
            return true;
        }
        Set<Object> overridden = method.getOverriddenMethods().stream().map(Element::getNativeType).collect(Collectors.toSet());
        ElementQuery<MethodElement> sameName = ElementQuery.ALL_METHODS.onlyDeclared().onlyInstance().named(method.getName());
        return JavaTypes.hierarchy(bean).stream()
                .filter(type -> !type.getName().equals(bean.getName()))
                .flatMap(type -> type.getEnclosedElements(sameName).stream())
                .filter(candidate -> candidate.getParameters().length == method.getParameters().length)
                .noneMatch(candidate -> isRestricted(candidate.getMethodAnnotationMetadata()) && !overridden.contains(candidate.getNativeType()));
    }

    /**
     * @param access  the annotations of a supertype, or of a method of it
     * @param applied the annotations that apply to the class or the method that could inherit them
     * @return whether an access annotation restricts the supertype or its method, and does not apply
     */
    private static boolean isLost(AnnotationMetadata access, AnnotationMetadata applied) {
        if (!isRestricted(access)) {
            return false;
        }
        for (String annotation : JavaTypes.ACCESS_ANNOTATIONS) {
            if (access.hasAnnotation(annotation) && applied.hasAnnotation(annotation)
                    || access.getAnnotationNamesByStereotype(annotation).stream().anyMatch(applied::hasAnnotation)) {
                return false;
            }
        }
        return true;
    }
}
