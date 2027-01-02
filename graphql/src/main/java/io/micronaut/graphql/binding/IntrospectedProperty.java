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
package io.micronaut.graphql.binding;

import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AccessorsStyle;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.graphql.binding.PropertyAccess.Access;
import io.micronaut.graphql.binding.PropertyAccess.Property;

import java.lang.annotation.Annotation;
import java.lang.annotation.Inherited;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What an introspection may read a property from. It calls a getter, or reads a field if it was told to,
 * and has the annotations of both as those of the property, and of the setter, whichever it reads. So these
 * may be other ones than what is read has.
 */
final class IntrospectedProperty {

    private static final String JSON_AUTO_DETECT = "com.fasterxml.jackson.annotation.JsonAutoDetect";

    /**
     * What a method is for that is not a getter, whatever its name is.
     */
    private static final Set<String> OTHER_ROLES = Set.of("jakarta.annotation.PostConstruct", "jakarta.annotation.PreDestroy", "jakarta.inject.Inject");

    private final Class<?> type;
    private final BeanIntrospection<?> reader;
    private final Set<Class<?>> hierarchy;
    private final Property property;
    private final List<Method> getters;
    private final List<Field> fields;

    /**
     * @param type      the type of the object
     * @param hierarchy the type, its superclasses and its interfaces
     * @param property  the property
     * @param reader    the introspection that reads it, of the type or a supertype
     */
    IntrospectedProperty(Class<?> type, Set<Class<?>> hierarchy, Property property, BeanIntrospection<?> reader) {
        this.type = type;
        this.reader = reader;
        this.hierarchy = hierarchy;
        this.property = property;
        List<Method> named = hierarchy.stream()
                .flatMap(current -> PropertyPermission.getters(current, property))
                .filter(getter -> !Modifier.isStatic(getter.getModifiers())).toList();
        this.getters = named.stream().filter(getter -> mayBeCalled(getter, named)).toList();
        Reading reading = Reading.of(reader, hierarchy);
        this.fields = hierarchy.stream()
                .filter(current -> !current.isRecord())
                .flatMap(this::fields)
                .filter(field -> isMarked(field) || reading.hasField(field) && !(reading.prefersGetters() && hasGetter(field))).toList();
    }

    /**
     * @return whether an introspection is the one that an annotation of the type itself makes. One of another
     * type may make it, too, and nothing tells what that says
     */
    static boolean isOfType(BeanIntrospection<?> reader) {
        String type = reader.getBeanType().getName();
        int simple = type.lastIndexOf('.') + 1;
        return reader.getClass().getName().equals(type.substring(0, simple) + "$" + type.substring(simple) + "$Introspection");
    }

    /**
     * @param named the methods with the name of a getter
     * @return whether an introspection may call one of them: that of a record calls the one of the name of the
     * property, and another one only if the property has no other, or an annotation may tell to
     */
    private boolean mayBeCalled(Method getter, List<Method> named) {
        boolean isOfName = isOfName(getter);
        if (type.isRecord()) {
            return isOfName;
        }
        return !isOfName || isTold(getter) || property.styled().contains(getter.getName()) || named.stream().allMatch(this::isOfName);
    }

    private boolean isOfName(Method getter) {
        return getter.getName().equals(property.name()) || KotlinClasses.nameOf(getter.getName()).equals(property.name());
    }

    /**
     * @return whether an introspection that prefers getters calls one for sure, rather than read the field
     */
    private boolean hasGetter(Field field) {
        return getters.stream().anyMatch(getter -> PropertyAccess.isOfInstance(getter) && !isOfName(getter) && getter.getReturnType() == field.getType()
                && Arrays.stream(getter.getAnnotations()).noneMatch(annotation -> OTHER_ROLES.contains(annotation.annotationType().getName())));
    }

    /**
     * @return whether an annotation may tell to read a method or a field that is not read otherwise, as
     * {@link Introspected.Property} does, and what is mapped to it, such as those of Jackson
     */
    private static boolean isTold(AnnotatedElement member) {
        return Arrays.stream(member.getAnnotations())
                .anyMatch(annotation -> !(annotation instanceof Deprecated) && PropertyAccess.access(annotation) == Access.NONE);
    }

    /**
     * @return whether an annotation tells to read a field rather than its getter
     */
    private static boolean isMarked(Field field) {
        Introspected.Property annotation = field.getAnnotation(Introspected.Property.class);
        return annotation != null && annotation.ignoreOtherAccessors();
    }

    /**
     * @return the fields of a class with the name of the property
     */
    private Stream<Field> fields(Class<?> declaring) {
        boolean kotlin = KotlinClasses.isKotlin(declaring);
        Set<String> names = PropertyAccess.getters(property.name(), kotlin);
        return Arrays.stream(declaring.getDeclaredFields())
                .filter(field -> !Modifier.isStatic(field.getModifiers()) && PropertyAccess.isReadBy(names, declaring, field, kotlin));
    }

    /**
     * @return whether one of the types has something that it may be read from
     */
    boolean isOf(List<Class<?>> types) {
        return Stream.concat(getters.stream(), fields.stream()).anyMatch(member -> types.contains(member.getDeclaringClass()));
    }

    /**
     * @return whether an annotation permits everyone to read each getter and each field that may be read
     */
    boolean isPermitted() {
        return !(getters.isEmpty() && fields.isEmpty())
                && PropertyPermission.isPermitted(type, getters, property, getter -> true)
                && fields.stream().allMatch(PropertyPermission::isPermitted);
    }

    /**
     * @param rule          the rule that the introspection has for the property
     * @param ofConstructor whether the constructor parameter that sets the property has it, which is that of the
     *                      property in Kotlin, if the class with the constructor declares what is read, and
     *                      no other member may have the rule
     * @return whether it is the rule of all that may be read, so that it does not matter which the introspection reads
     */
    boolean hasRule(AccessRule rule, boolean ofConstructor) {
        List<Read> read = read();
        return !read.isEmpty() && read.stream().allMatch(found -> found.annotations().isEmpty()
                ? ofConstructor && found.declaring() == reader.getBeanType() && !isOfOther(rule) : rule.equals(DeclaredRule.of(found.annotations())));
    }

    /**
     * @return whether the introspection may have the rule from a member that it does not read: a method that sets the
     * property, or the field of a superclass. Nothing tells at run time whether a constructor parameter declares the
     * property, or only has its name
     */
    private boolean isOfOther(AccessRule rule) {
        Predicate<Method> isSetter = setters();
        return hierarchy.stream()
                .flatMap(current -> Stream.concat(Arrays.stream(current.getDeclaredMethods()).filter(isSetter),
                        Stream.ofNullable(PropertyAccess.declaredField(current, property.name()))))
                .map(member -> annotations(Stream.of(member)))
                .filter(annotations -> !annotations.isEmpty())
                .map(DeclaredRule::of)
                .anyMatch(other -> other == null || rule.equals(other));
    }

    /**
     * @return what tells the methods that an introspection may set the property with: those with its name, and the
     * prefix {@code set}, one that the type sets, or none
     */
    private Predicate<Method> setters() {
        String property = this.property.name().toLowerCase(Locale.ROOT);
        // Kotlin names the setter of isOpen setOpen
        List<String> names = property.startsWith("is") ? List.of(property, property.substring(2)) : List.of(property);
        Set<String> setters = Stream.concat(Stream.of("", AccessorsStyle.DEFAULT_WRITE_PREFIX), Stream.of(reader.stringValues(AccessorsStyle.class, "writePrefixes")))
                .flatMap(prefix -> names.stream().map(name -> prefix.toLowerCase(Locale.ROOT) + name)).collect(Collectors.toSet());
        // another class that the introspection is made for may set another prefix, and nothing tells which
        Predicate<String> isSetter = isOfType(reader) ? setters::contains : method -> names.stream().anyMatch(method::endsWith);
        return method -> method.getParameterCount() > 0 && isSetter.test(KotlinClasses.nameOf(method.getName()).toLowerCase(Locale.ROOT));
    }

    /**
     * @return the access annotations of each getter and each field that may be read: for a getter, its own, or
     * else those of the field beside it, or else those that it inherits
     */
    private List<Read> read() {
        Map<String, List<Read>> called = new LinkedHashMap<>();
        PropertyPermission.inOrder(getters).forEach(getter -> {
            List<Read> found = called.computeIfAbsent(PropertyPermission.signature(type, getter), _ -> new ArrayList<>());
            Set<Annotation> annotations = annotations(getter);
            Class<?> declaring = getter.getDeclaringClass();
            found.add(new Read(declaring, annotations.isEmpty() && found.isEmpty() ? annotationsOfField(declaring) : annotations));
        });
        return Stream.concat(called.values().stream().flatMap(IntrospectedProperty::effective),
                fields.stream().map(field -> new Read(field.getDeclaringClass(), annotations(field)))).toList();
    }

    /**
     * @param getters a getter, and then each one that it overrides
     * @return the getter with its own annotations, or else with those of each of the others, where none stands for
     * those that it does not inherit
     */
    private static Stream<Read> effective(List<Read> getters) {
        Read own = getters.getFirst();
        List<Set<Annotation>> overridden = getters.stream().map(Read::annotations).filter(found -> !found.isEmpty()).toList();
        return own.annotations().isEmpty() && !overridden.isEmpty()
                ? overridden.stream().map(found -> new Read(own.declaring(), isInherited(found) ? found : Set.of()))
                : Stream.of(own);
    }

    /**
     * @return whether a getter that overrides another one inherits its access annotations
     */
    static boolean isInherited(Method overridden) {
        return isInherited(annotations(overridden));
    }

    private static boolean isInherited(Set<Annotation> annotations) {
        return annotations.stream().allMatch(annotation -> annotation.annotationType().isAnnotationPresent(Inherited.class));
    }

    /**
     * @return the access annotations of the field of a class with the name of the property
     */
    private Set<Annotation> annotationsOfField(Class<?> declaring) {
        Field field = PropertyAccess.declaredField(declaring, property.name());
        return field == null || Modifier.isStatic(field.getModifiers()) ? Set.of() : annotations(field);
    }

    private static Set<Annotation> annotations(Method getter) {
        return annotations(getter.getDeclaringClass(), getter, getter.getName());
    }

    private static Set<Annotation> annotations(Field field) {
        return annotations(field.getDeclaringClass(), field, KotlinClasses.getterOf(field.getName()));
    }

    /**
     * @param getter the name of the getter of the property in Kotlin, whose annotations another method has
     */
    private static Set<Annotation> annotations(Class<?> declaring, AnnotatedElement element, String getter) {
        Stream<Method> ofProperty = KotlinClasses.isKotlin(declaring) ? Arrays.stream(declaring.getDeclaredMethods())
                .filter(method -> KotlinClasses.isOfAnnotations(method.getName()) && KotlinClasses.annotatedBy(method.getName()).equals(getter)) : Stream.empty();
        return annotations(Stream.concat(Stream.of(element), ofProperty));
    }

    private static Set<Annotation> annotations(Stream<? extends AnnotatedElement> elements) {
        return elements.flatMap(annotated -> Arrays.stream(annotated.getDeclaredAnnotations()))
                .filter(annotation -> PropertyAccess.access(annotation) != Access.NONE).collect(Collectors.toSet());
    }

    /**
     * A getter or a field that may be read.
     *
     * @param declaring   the class that declares it
     * @param annotations the access annotations that it has
     */
    private record Read(Class<?> declaring, Set<Annotation> annotations) {
    }

    /**
     * How an introspection reads the properties of a type, as far as the annotations of the type tell.
     *
     * @param prefersGetters whether it reads a field only if there is no getter that it can call
     * @param readsFields    whether it reads a field that no annotation tells to read
     * @param readsPrivate   whether it may read a private field
     */
    private record Reading(boolean prefersGetters, boolean readsFields, boolean readsPrivate) {

        static Reading of(BeanIntrospection<?> reader, Set<Class<?>> hierarchy) {
            AnnotationMetadata metadata = reader.getAnnotationMetadata();
            List<Introspected> annotations = hierarchy.stream().flatMap(type -> PropertyAccess.annotations(type, Introspected.class)).toList();
            boolean isKnown = IntrospectedProperty.isOfType(reader)
                    && (metadata.hasStereotype(Introspected.class) || !annotations.isEmpty())
                    && hierarchy.stream().noneMatch(Reading::isAutoDetected);
            List<String> kinds = List.of(metadata.stringValues(Introspected.class, "accessKind"));
            List<String> visibility = List.of(metadata.stringValues(Introspected.class, "visibility"));
            String method = Introspected.AccessKind.METHOD.name();
            String field = Introspected.AccessKind.FIELD.name();
            String any = Introspected.Visibility.ANY.name();
            return new Reading(
                    isKnown && (kinds.isEmpty() || kinds.contains(method))
                            && annotations.stream().allMatch(annotation -> List.of(annotation.accessKind()).contains(Introspected.AccessKind.METHOD)),
                    // it reads the fields of a configuration, too, which these annotations do not tell
                    !isKnown || kinds.contains(field) || metadata.hasStereotype(ConfigurationReader.class)
                            || annotations.stream().anyMatch(annotation -> List.of(annotation.accessKind()).contains(Introspected.AccessKind.FIELD)),
                    !isKnown || visibility.contains(any)
                            || annotations.stream().anyMatch(annotation -> List.of(annotation.visibility()).contains(Introspected.Visibility.ANY)));
        }

        /**
         * @return whether an annotation of Jackson may tell to read the fields of a class
         */
        private static boolean isAutoDetected(Class<?> type) {
            return PropertyAccess.annotations(type, Annotation.class).anyMatch(annotation -> annotation.annotationType().getName().equals(JSON_AUTO_DETECT));
        }

        boolean hasField(Field field) {
            return (readsFields || isTold(field)) && (readsPrivate || !Modifier.isPrivate(field.getModifiers()));
        }
    }
}
