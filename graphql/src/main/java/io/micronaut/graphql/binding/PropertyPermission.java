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

import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.graphql.binding.PropertyAccess.Access;
import io.micronaut.graphql.binding.PropertyAccess.Property;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Whether everyone may read a property of a type that an access annotation restricts, as one of the
 * property permits it. Only what the property is read from tells, in the order in which GraphQL Java
 * looks for it. What only may belong to the property permits nobody, such as a field of another name, or
 * one that the getter does not read, as a class overrides the getter beside it.
 */
final class PropertyPermission {

    private PropertyPermission() {
    }

    /**
     * @param type      a type that is restricted
     * @param hierarchy the type, its superclasses and its interfaces
     * @param property  the property
     * @return whether an annotation of the property permits everyone to read it
     */
    static boolean isPermitted(Class<?> type, Set<Class<?>> hierarchy, Property property) {
        List<Method> getters = hierarchy.stream()
                .flatMap(current -> PropertyAccess.ifRegistered(() -> getters(current, property), List.<Method>of()).stream()).toList();
        if (property.called()) {
            return isPermitted(type, getters, property, PropertyAccess::isOfInstance);
        }
        // the type of the property in the schema tells whether isContent() is called, or a field is read,
        // but getContent() of a class is called for any type, even if it is private or static
        boolean called = !property.introspected() && getters.stream()
                .anyMatch(getter -> getter.getName().equals(property.getter()) && !getter.getDeclaringClass().isInterface());
        List<Method> others = getters.stream().filter(getter -> isOther(getter, property)).toList();
        List<Field> fields = called ? List.of() : hierarchy.stream()
                .map(current -> PropertyAccess.ifRegistered(() -> PropertyAccess.declaredField(current, property.name()), null))
                .filter(Objects::nonNull)
                .filter(field -> field.getDeclaringClass() == type || !Modifier.isPrivate(field.getModifiers())).toList();
        return !(others.isEmpty() && fields.isEmpty()) && isPermitted(type, others, property, getter -> true)
                && fields.stream().allMatch(field -> isPermitted(field) || hasGetter(field, others));
    }

    /**
     * @return whether a method may be called if none is called for sure: one of the name of the property only
     * by GraphQL Java and if it is public, and one with another prefix only by an introspection
     */
    private static boolean isOther(Method getter, Property property) {
        String name = getter.getName();
        return property.introspected() ? !name.equals(property.name())
                : (!name.equals(property.name()) || PropertyAccess.isOfInstance(getter))
                && (!property.styled().contains(name) || PropertyAccess.getters(property.name(), true).contains(name));
    }

    /**
     * @return whether one of the methods is the getter of a field: it is beside it and returns its type
     */
    private static boolean hasGetter(Field field, List<Method> getters) {
        return getters.stream().anyMatch(getter -> getter.getDeclaringClass() == field.getDeclaringClass()
                && ReflectionUtils.getWrapperType(getter.getReturnType()) == ReflectionUtils.getWrapperType(field.getType()));
    }

    /**
     * @return the methods of a class that may read a property, without those that the compiler adds, and
     * those that are not called as they take the environment: GraphQL Java passes it to getters only
     */
    private static List<Method> getters(Class<?> type, Property property) {
        return PropertyAccess.declaredGetters(type, property)
                .filter(method -> !method.isBridge() && !KotlinClasses.isOfAnnotations(method.getName()))
                .filter(method -> method.getParameterCount() == 0 || !property.introspected() && !method.getName().equals(property.name())).toList();
    }

    /**
     * @param type    the type of the object
     * @param getters methods of it and its supertypes, those of a class before those of its supertypes
     * @param called  which of them may be called
     * @return whether an annotation permits everyone to call each of these, on the method, on one that it
     * overrides, or on the field that it reads
     */
    private static boolean isPermitted(Class<?> type, List<Method> getters, Property property, Predicate<Method> called) {
        Map<String, Access> permitted = new HashMap<>();
        Set<String> ofClasses = new HashSet<>();
        Set<String> signatures = new HashSet<>();
        for (Method getter : getters) {
            String signature = signature(type, getter);
            // that of the class is called, rather than those that it overrides
            boolean readsField = !getter.getDeclaringClass().isInterface() && ofClasses.add(signature)
                    && readsPermittedField(getter, property);
            permitted.merge(signature, readsField ? Access.PERMITTED : access(getter), Access::and);
            if (called.test(getter)) {
                signatures.add(signature);
            }
        }
        return signatures.stream().allMatch(signature -> permitted.get(signature) == Access.PERMITTED);
    }

    /**
     * @return what a method has in common with those that it overrides only: one that takes the environment
     * is another method, as is one that cannot be overridden
     */
    private static String signature(Class<?> type, Method getter) {
        Class<?> declaring = getter.getDeclaringClass();
        int modifiers = getter.getModifiers();
        boolean isInherited = Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers)
                || !Modifier.isPrivate(modifiers) && declaring.getPackage() == type.getPackage();
        return getter.getName() + getter.getParameterCount() + (isInherited && !Modifier.isStatic(modifiers) ? "" : declaring.getName());
    }

    /**
     * @return whether a getter reads the field of the very name of the property beside it, and everyone may
     * read that: a static one reads a static field only, another one not that of a companion object, and it
     * is not known what one reads that is only a getter for GraphQL Java
     */
    private static boolean readsPermittedField(Method getter, Property property) {
        Class<?> type = getter.getDeclaringClass();
        Field field = PropertyAccess.declaredField(type, property.name());
        if (field == null || getter.getReturnType() == void.class
                || (Modifier.isStatic(getter.getModifiers()) ? !Modifier.isStatic(field.getModifiers()) : PropertyAccess.isOfCompanion(type, field))) {
            return false;
        }
        String name = KotlinClasses.nameOf(getter.getName());
        return (PropertyAccess.getters(property.name(), true).contains(name) || property.styled().contains(name)) && isPermitted(field);
    }

    private static boolean isPermitted(Field field) {
        return access(field.getDeclaringClass(), PropertyAccess.access(field), KotlinClasses.getterOf(field.getName()), true) == Access.PERMITTED;
    }

    private static Access access(Method getter) {
        return access(getter.getDeclaringClass(), PropertyAccess.access(getter), getter.getName(), false);
    }

    /**
     * @param type     a class
     * @param declared the access that the annotations of a getter or a field of the class set
     * @param getter   the name of the getter
     * @param shortened whether it is the name without what Kotlin adds to it
     * @return the access with what the annotations of its Kotlin property set, which another method has
     */
    private static Access access(Class<?> type, Access declared, String getter, boolean shortened) {
        if (!KotlinClasses.isKotlin(type)) {
            return declared;
        }
        @Nullable Class<?> nested = type.isInterface() ? KotlinClasses.defaultImpls(type) : null;
        return Stream.concat(Arrays.stream(type.getDeclaredMethods()), nested == null ? Stream.empty() : Arrays.stream(nested.getDeclaredMethods()))
                .filter(method -> KotlinClasses.isOfAnnotations(method.getName()))
                .filter(method -> (shortened ? KotlinClasses.nameOf(method.getName()) : KotlinClasses.annotatedBy(method.getName())).equals(getter))
                .map(PropertyAccess::access)
                .reduce(declared, Access::and);
    }
}
