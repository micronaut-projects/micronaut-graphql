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

import graphql.execution.DataFetcherResult;
import graphql.schema.DataFetchingEnvironment;
import io.micronaut.core.annotation.AccessorsStyle;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.BeanConstructor;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.reflect.GenericTypeUtils;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.NativeImageUtils;
import io.micronaut.graphql.annotation.GraphQLAccessChecked;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.lang.annotation.Repeatable;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The access rule of a property that the default property fetcher reads, from the access
 * annotations of the property, or of its type, as for a resolver method and its bean.
 *
 * @since 6.0.0
 */
@Internal
public final class PropertyAccess {

    private static final PropertyAccess DENY_ALL = new PropertyAccess(AccessRule.DENY);

    private static final String CREATOR = Creator.class.getName();

    /**
     * The annotations that a processor of Micronaut replaces with the one of a creator.
     */
    private static final Set<String> REPLACED_CREATORS = Set.of(
            "jakarta.json.bind.annotation.JsonbCreator",
            "org.bson.codecs.pojo.annotations.BsonCreator");

    /**
     * The annotations that a processor of Micronaut adds the one of a creator to.
     */
    private static final Set<String> MAPPED_CREATORS = Set.of(
            "com.fasterxml.jackson.annotation.JsonCreator",
            "org.springframework.data.annotation.PersistenceConstructor");

    /**
     * What an introspection has for a Kotlin constructor or method without these annotations.
     */
    private static final Set<String> NULL_SAFETY = Set.of(AnnotationUtil.NON_NULL, AnnotationUtil.NULLABLE);

    private final AccessRule rule;

    private PropertyAccess(AccessRule rule) {
        this.rule = rule;
    }

    /**
     * @param property the annotation metadata of the property
     * @param type     the annotation metadata of the type the property belongs to
     * @return the rule of the property, or {@code null} if it has none, or one that permits everyone
     */
    public static @Nullable PropertyAccess of(AnnotationMetadata property, AnnotationMetadata type) {
        AccessRule rule = AccessRule.ofProperty(property, type).orElse(null);
        return rule == null || rule.permitAll() ? null : new PropertyAccess(rule);
    }

    /**
     * Whether the introspection of a property carries what decides its access, so that nothing is
     * to be looked for by reflection: the property has an access annotation of its own, even one
     * that permits everyone, such as {@code @Secured("isAnonymous()")}, which takes precedence over
     * any other, or the GraphQL annotation processor checked at compile time that the
     * introspection carries every access annotation of the type. An annotation of the type alone
     * does not decide it, as one that a getter declares in an interface takes precedence.
     *
     * @param property the annotation metadata of the property
     * @param type     the annotation metadata of the type the property belongs to
     * @return whether the introspection decides the access of the property
     */
    public static boolean isDecided(AnnotationMetadata property, AnnotationMetadata type) {
        return type.hasDeclaredAnnotation(GraphQLAccessChecked.class)
                || AccessRule.ofProperty(property, AnnotationMetadata.EMPTY_METADATA).isPresent();
    }

    /**
     * @return the access rule that denies every user
     */
    public static PropertyAccess denyAll() {
        return DENY_ALL;
    }

    /**
     * Whether a property of a type has an access annotation that restricts it, as the class
     * declares it: on its getter, its record accessor, its field or a constructor parameter of its
     * name, in the type, a superclass or an interface, or else on the type, a superclass or an
     * interface, unless the property's own annotation permits everyone. It finds what the
     * introspection of a type may not carry, such as one generated without annotation metadata, or
     * that excludes the property.
     *
     * <p>It reads the declared methods, fields and constructors of the type and its superclasses,
     * and their annotations, by reflection. In a native image, the {@link AccessAnnotationsFeature}
     * registers those of the types with an access annotation. It throws a {@link LinkageError} if they
     * cannot be read, as they name a missing class, or the image was built without the feature.</p>
     *
     * @param type         the type
     * @param propertyName the name of the property
     * @param checked      the property of the introspection of a supertype whose access annotations,
     *                     and those of its supertypes, are checked otherwise, so that only those that
     *                     the type adds count, or {@code null} if there is none
     * @return whether an access annotation restricts the property
     */
    public static boolean isRestricted(Class<?> type, String propertyName, @Nullable BeanProperty<?, ?> checked) {
        if (NativeImageUtils.inImageRuntimeCode()) {
            ImageAccessAnnotations.check();
        }
        Set<Class<?>> hierarchy = hierarchy(type);
        Set<String> styled = styledGetters(hierarchy, propertyName);
        Set<Class<?>> checkedTypes = checked == null ? Set.of() : hierarchy(checked.getDeclaringBean().getBeanType());
        List<Class<?>> added = hierarchy.stream().filter(current -> !checkedTypes.contains(current)).toList();
        if (added.stream().anyMatch(current -> isRestrictedBy(current, propertyName, styled))) {
            return true;
        }
        // the annotation of a property takes precedence over an annotation of the type, also one that
        // only the introspection of the supertype has, whatever it says
        return (checked == null || AccessRule.ofProperty(checked.getAnnotationMetadata(), AnnotationMetadata.EMPTY_METADATA).isEmpty())
                && added.stream().anyMatch(current -> access(current) == Access.RESTRICTED)
                && !isPermitted(type, hierarchy, propertyName, styled);
    }

    /**
     * @return the names of the methods that read a property in the introspection of a type that sets
     * other prefixes than {@code get}
     */
    private static Set<String> styledGetters(Set<Class<?>> hierarchy, String propertyName) {
        return hierarchy.stream()
                .map(type -> type.getAnnotation(AccessorsStyle.class))
                .filter(Objects::nonNull)
                .flatMap(style -> Arrays.stream(style.readPrefixes()))
                .map(prefix -> prefix.isEmpty() ? propertyName : prefix + capitalize(propertyName))
                .collect(Collectors.toSet());
    }

    private static String capitalize(String name) {
        return name.isEmpty() ? name : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    /**
     * @param name the name of a property, a field or a constructor parameter
     * @return the names of the methods that may read it
     */
    private static Set<String> getters(String name) {
        String capitalized = capitalize(name);
        Set<String> getters = new HashSet<>(List.of("get" + capitalized, "is" + capitalized, name));
        if (name.length() > 1 && Character.isLowerCase(name.charAt(0)) && Character.isUpperCase(name.charAt(1))) {
            // geteMail() reads the property eMail
            getters.addAll(List.of("get" + name, "is" + name));
        }
        return getters;
    }

    /**
     * @param name   the name of a property
     * @param kotlin whether a class is compiled from Kotlin
     * @return the names of the methods of the class that may read it, whose property may have the name of
     * its getter with what Kotlin adds to it
     */
    private static Set<String> getters(String name, boolean kotlin) {
        Set<String> getters = getters(name);
        String declared = kotlin ? KotlinClasses.nameOf(name) : name;
        if (!declared.equals(name)) {
            getters.addAll(getters(declared));
        }
        return getters;
    }

    /**
     * @return whether a method has one of the names, without what Kotlin adds to it
     */
    private static boolean isNamed(Method method, Set<String> names, boolean kotlin) {
        return names.contains(method.getName()) || kotlin && names.contains(KotlinClasses.nameOf(method.getName()));
    }

    /**
     * @return whether one of the methods that may read a property may read a field of a class, too, by its
     * own name or the one in it: Kotlin adds a word to the name of a field for a delegate, and Groovy
     * names the one of a lazy property {@code $name}, and that of a trait that the class implements after
     * the trait, as {@code example_Trait__name}
     */
    private static boolean isReadBy(Set<String> getters, Class<?> type, Field field, boolean kotlin) {
        String name = field.getName();
        return isReadBy(getters, name)
                || kotlin && isReadBy(getters, KotlinClasses.nameOf(name))
                || name.startsWith("$") && isReadBy(getters, name.substring(1)) && declaredField(type, name.substring(1)) == null
                || name.contains("__") && hierarchy(type).stream()
                        .filter(Class::isInterface)
                        .map(implemented -> implemented.getName().replace('.', '_') + "__")
                        .anyMatch(prefix -> name.startsWith(prefix) && isReadBy(getters, name.substring(prefix.length())));
    }

    /**
     * @return whether one of the methods that may read a property may read a field or a parameter of the
     * name, too: {@code isActive()} reads the property {@code active}, and in Kotlin {@code isActive}
     */
    private static boolean isReadBy(Set<String> getters, String name) {
        return !Collections.disjoint(getters, getters(name));
    }

    /**
     * @param method a method
     * @return whether GraphQL Java may read a property with it, if it has the name of a getter: it has no
     * parameter, or only the environment of the field
     */
    static boolean isGetter(Method method) {
        return method.getParameterCount() == 0
                || method.getParameterCount() == 1 && method.getParameterTypes()[0] == DataFetchingEnvironment.class;
    }

    /**
     * @return whether an access annotation restricts a property on a getter, the record accessor, the field
     * or a constructor parameter that a class itself declares, or on what Kotlin has of the property. What
     * only may be one of these restricts it too
     */
    private static boolean isRestrictedBy(Class<?> type, String propertyName, Set<String> styled) {
        return ifRegistered(() -> {
            if (hasRestriction(declaredGetters(type, propertyName, styled))) {
                return true;
            }
            boolean kotlin = KotlinClasses.isKotlin(type);
            Set<String> getters = getters(propertyName, kotlin);
            return type.isRecord() && hasRestriction(Arrays.stream(recordComponents(type))
                            .filter(component -> isReadBy(getters, component.getName())))
                    || Arrays.stream(type.getDeclaredFields())
                            .filter(field -> isReadBy(getters, type, field, kotlin))
                            .anyMatch(field -> access(field) == Access.RESTRICTED
                                    || kotlin && (isRestrictedByCompanion(type, field) || isRestrictedByRenamedGetter(type, getters, field)))
                    || isRestrictedByConstructor(type, getters);
        }, false);
    }

    private static boolean hasRestriction(Stream<? extends AnnotatedElement> elements) {
        return elements.anyMatch(element -> access(element) == Access.RESTRICTED);
    }

    /**
     * Whether everyone may read a property of a type that is restricted, as an access annotation of the
     * property permits it. Only what the property is read from tells: each of its getters, with an
     * annotation of its own, of one that it overrides, or of the field of its very name beside it, or
     * without a getter that field. What only may belong to the property permits nobody, such as a field of
     * another name, or one that the getter does not read, as a class overrides the getter beside it.
     */
    private static boolean isPermitted(Class<?> type, Set<Class<?>> hierarchy, String propertyName, Set<String> styled) {
        Set<String> names = getters(propertyName, true);
        names.addAll(styled);
        Map<String, Access> getters = new HashMap<>();
        Set<String> called = new HashSet<>();
        List<Access> fields = new ArrayList<>();
        for (Class<?> current : hierarchy) {
            Field field = ifRegistered(() -> declaredField(current, propertyName), null);
            Access ofField = field == null ? Access.NONE : access(field);
            for (Method getter : calledGetters(current, propertyName, styled)) {
                String signature = signature(type, getter);
                boolean readsField = !current.isInterface() && called.add(signature) && mayReadField(getter, field, names);
                getters.merge(signature, readsField ? access(getter).and(ofField) : access(getter), Access::and);
            }
            if (field != null && (current == type || !Modifier.isPrivate(field.getModifiers()))) {
                fields.add(ofField);
            }
        }
        Collection<Access> read = getters.isEmpty() ? fields : getters.values();
        return !read.isEmpty() && read.stream().allMatch(access -> access == Access.PERMITTED);
    }

    /**
     * @return what a getter has in common with those that it overrides, and with the method that has the
     * annotations of its property in Kotlin. One that takes the environment is another method, and a
     * method that cannot be overridden has nothing in common with any other
     */
    private static String signature(Class<?> type, Method getter) {
        String name = KotlinClasses.annotatedBy(getter.getName());
        int modifiers = getter.getModifiers();
        boolean isInherited = Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers)
                || !Modifier.isPrivate(modifiers) && getter.getDeclaringClass().getPackage() == type.getPackage();
        boolean isOverridden = isInherited && (!Modifier.isStatic(modifiers) || !name.equals(getter.getName()));
        return name + getter.getParameterCount() + (isOverridden ? "" : getter.getDeclaringClass().getName());
    }

    private static List<Method> calledGetters(Class<?> type, String propertyName, Set<String> styled) {
        return ifRegistered(() -> declaredGetters(type, propertyName, styled)
                // GraphQL Java calls a method of the name of the property only if it is public
                .filter(getter -> Modifier.isPublic(getter.getModifiers()) || !getter.getName().equals(propertyName)
                        || styled.contains(propertyName))
                .toList(), List.of());
    }

    /**
     * @param names the names that a getter of the property has, without what Kotlin adds to it
     * @return whether a getter may read the field of a property beside it, rather than something else: a
     * static one does not, unless the field is, and neither may one of another name that GraphQL Java
     * takes for a getter
     */
    private static boolean mayReadField(Method getter, @Nullable Field field, Set<String> names) {
        return field != null && names.contains(KotlinClasses.nameOf(getter.getName()))
                && (Modifier.isStatic(field.getModifiers()) || !Modifier.isStatic(getter.getModifiers())
                        || !KotlinClasses.annotatedBy(getter.getName()).equals(getter.getName()));
    }

    private static @Nullable Field declaredField(Class<?> type, String name) {
        return Arrays.stream(type.getDeclaredFields()).filter(field -> field.getName().equals(name)).findFirst().orElse(null);
    }

    /**
     * @return the methods that may read a property and that a class itself declares, and those that have
     * the annotations of the property in Kotlin
     */
    private static Stream<Method> declaredGetters(Class<?> type, String propertyName, Set<String> styled) {
        boolean kotlin = KotlinClasses.isKotlin(type);
        Class<?> annotated = type.isInterface() ? ifRegistered(() -> KotlinClasses.defaultImpls(type), null) : null;
        List<Method> methods = Stream.concat(Arrays.stream(type.getDeclaredMethods()),
                        annotated == null ? Stream.empty() : Arrays.stream(annotated.getDeclaredMethods()))
                .filter(method -> mayRead(method, propertyName))
                .toList();
        // GraphQL Java reads a property content with Content(), and, without any of these, with getcontent()
        Set<String> names = getters(propertyName, kotlin);
        names.add(capitalize(propertyName));
        names.addAll(styled);
        List<Method> getters = methods.stream().filter(method -> isNamed(method, names, kotlin)).toList();
        Set<String> others = Set.of("get" + propertyName, "is" + propertyName);
        return getters.isEmpty() ? methods.stream().filter(method -> isNamed(method, others, kotlin)) : getters.stream();
    }

    /**
     * @return whether a method may read a property, if it has the name of a getter of it, or has the
     * annotations of a property in Kotlin: it returns something, and GraphQL Java does not call a static
     * one of the name of the property
     */
    private static boolean mayRead(Method method, String propertyName) {
        String name = method.getName();
        return isGetter(method) && (!KotlinClasses.annotatedBy(name).equals(name)
                || method.getReturnType() != void.class
                        && !(Modifier.isStatic(method.getModifiers()) && (name.equals(propertyName) || name.equals(capitalize(propertyName)))));
    }

    /**
     * @return whether an access annotation restricts a method of a Kotlin class that may be the getter of
     * a property with another name, which {@code @JvmName} gives it, and nothing tells at run time: one
     * that returns the type of its field, if the property has no getter by its own name, and that is not
     * the one that Kotlin gives another property. GraphQL Java reads the field then
     */
    private static boolean isRestrictedByRenamedGetter(Class<?> type, Set<String> getters, Field field) {
        Method[] methods = type.getDeclaredMethods();
        if (isOfCompanion(type, field) || !mayHaveGetter(field, methods)) {
            return false;
        }
        List<Method> candidates = Arrays.stream(methods)
                .filter(method -> method.getParameterCount() == 0 && method.getReturnType() == field.getType()).toList();
        Set<String> getter = Set.of(KotlinClasses.getterOf(KotlinClasses.nameOf(field.getName())));
        // a function of the name of the property is not its getter, but what is read if it is public
        if (candidates.stream().anyMatch(method -> isNamed(method, getter, true)
                || Modifier.isPublic(method.getModifiers()) && isNamed(method, getters, true))) {
            return false;
        }
        Set<String> names = candidates.stream().map(method -> KotlinClasses.nameOf(method.getName())).collect(Collectors.toSet());
        for (Field other : type.getDeclaredFields()) {
            if (!other.equals(field) && other.getType() == field.getType()) {
                names.remove(KotlinClasses.getterOf(other.getName()));
            }
        }
        return hasRestriction(Arrays.stream(methods).filter(method -> method.getParameterCount() == 0 && isNamed(method, names, true)));
    }

    /**
     * @return whether the property of a field may have a getter: others may set the field of one that has
     * only if it has a setter, too
     */
    private static boolean mayHaveGetter(Field field, Method[] methods) {
        return Modifier.isPrivate(field.getModifiers())
                || !Modifier.isFinal(field.getModifiers()) && Arrays.stream(methods).anyMatch(method -> method.getReturnType() == void.class
                        && Arrays.equals(method.getParameterTypes(), new Class<?>[] {field.getType()}));
    }

    /**
     * @return whether an access annotation restricts a property of the companion object of a Kotlin class,
     * or the companion object, as the field is in the class itself, without the annotations of either
     */
    private static boolean isRestrictedByCompanion(Class<?> type, Field field) {
        String name = KotlinClasses.nameOf(field.getName());
        return isOfCompanion(type, field) && hasRestriction(companions(type)
                .flatMap(companion -> hierarchy(companion).stream())
                .flatMap(declaring -> Stream.concat(Stream.of(declaring), declaredGetters(declaring, name, Set.of()))));
    }

    private static boolean isOfCompanion(Class<?> type, Field field) {
        return Modifier.isStatic(field.getModifiers()) && companions(type).findAny().isPresent();
    }

    /**
     * @param lookup    looks at the members of a class
     * @param otherwise the result if the class is not registered in a native image, as it has no access
     *                  annotation then
     */
    private static <T extends @Nullable Object> T ifRegistered(Supplier<T> lookup, T otherwise) {
        try {
            return lookup.get();
        } catch (LinkageError e) {
            if (NativeImageUtils.inImageRuntimeCode() && ImageAccessAnnotations.isUnregistered(e)) {
                return otherwise;
            }
            throw e;
        }
    }

    private static RecordComponent[] recordComponents(Class<?> type) {
        try {
            return type.getRecordComponents();
        } catch (Error e) {
            if (NativeImageUtils.inImageRuntimeCode() && !(e instanceof LinkageError || e instanceof VirtualMachineError)) {
                // the error of its own that an image has for a record that is not registered, which has
                // no access annotation then
                return new RecordComponent[0];
            }
            throw e;
        }
    }

    /**
     * @return whether an access annotation restricts a parameter of the name of the property in a
     * constructor that a class itself declares: Kotlin gives an annotation of a property in the
     * constructor to the parameter. A restricted parameter whose name is not known may set any
     * property.
     */
    private static boolean isRestrictedByConstructor(Class<?> type, Set<String> getters) {
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            Parameter[] parameters = constructor.getParameters();
            for (int i = 0; i < parameters.length; i++) {
                if (access(parameters[i]) == Access.RESTRICTED) {
                    String name = parameterName(constructor, parameters[i], i);
                    if (name == null || isReadBy(getters, name)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * @return the name of a restricted parameter of a constructor, which the class file has only if
     * the compiler was told so, but the introspection of the class has for the constructors that it
     * describes, or {@code null} if neither tells
     */
    private static @Nullable String parameterName(Constructor<?> constructor, Parameter parameter, int index) {
        if (parameter.isNamePresent()) {
            return parameter.getName();
        }
        BeanIntrospection<?> introspection = BeanIntrospector.SHARED.findIntrospection(constructor.getDeclaringClass()).orElse(null);
        if (introspection == null) {
            return null;
        }
        try {
            boolean mayBeMethod = true;
            for (BeanConstructor<?> described : introspection.getConstructors()) {
                if (mayBeMethod ? describes(described, constructor, index) : isTarget(described, constructor)) {
                    Argument<?> argument = described.getArguments()[index];
                    return of(argument.getAnnotationMetadata(), AnnotationMetadata.EMPTY_METADATA) != null ? argument.getName() : null;
                }
                // the first one creates the type, and only that one is a method if the type has a creator
                mayBeMethod = false;
            }
        } catch (LinkageError e) {
            if (NativeImageUtils.inImageRuntimeCode() && ImageAccessAnnotations.isUnregistered(e)) {
                return null;
            }
            throw e;
        }
        return null;
    }

    private static boolean isTarget(BeanConstructor<?> described, Constructor<?> constructor) {
        return KotlinClasses.declared(constructor).equals(described.getTargetConstructor());
    }

    /**
     * Whether an introspection describes this constructor, rather than another one, or a method that
     * creates the type. An introspection takes such a method for the constructor with the same
     * parameters if it was compiled with a version of Micronaut before 5.2.2, or if the method is one
     * of a Kotlin companion object. It has the annotations of the method and of its parameters then. If
     * there are methods like the constructor, it is only known to be the one if the introspection has an
     * annotation that the constructor has and none of the methods, on itself or on the restricted
     * parameter.
     *
     * @param described   what the introspection describes
     * @param constructor the constructor
     * @param index       the index of a parameter that an access annotation restricts
     * @return whether it is known to be this constructor
     */
    static boolean describes(BeanConstructor<?> described, Constructor<?> constructor, int index) {
        if (!isTarget(described, constructor)) {
            return false;
        }
        AnnotationMetadata metadata = described.getAnnotationMetadata();
        if (!metadata.hasStereotype(Creator.class)) {
            return true;
        }
        List<Method> methods = methodsLike(constructor);
        return methods.isEmpty()
                || hasAnnotationsOf(constructor, methods, metadata)
                || hasRestrictionOf(constructor.getParameters()[index],
                        methods.stream().map(method -> method.getParameters()[index]).toList(),
                        described.getArguments()[index].getAnnotationMetadata());
    }

    /**
     * @return whether the introspection has an annotation that only the constructor has, and none that
     * the constructor lacks and that makes a creator, or that a method has. The annotations are those of
     * the constructor itself, as an introspection has those of the type for a static method, too.
     */
    private static boolean hasAnnotationsOf(Constructor<?> constructor, List<Method> methods, AnnotationMetadata metadata) {
        Set<String> recorded = metadata.getAnnotationNames();
        Set<String> declared = metadata.getDeclaredAnnotationNames();
        Set<String> creators = creators(metadata);
        Set<String> own = annotationNames(constructor).collect(Collectors.toSet());
        Set<String> others = methods.stream().flatMap(PropertyAccess::annotationNames).collect(Collectors.toSet());
        return own.stream().anyMatch(name -> declared.contains(REPLACED_CREATORS.contains(name) ? CREATOR : name)
                        && !others.contains(name) && !NULL_SAFETY.contains(name))
                && recorded.stream().allMatch(name -> !creators.contains(name) || name.equals(CREATOR) || own.contains(name))
                && others.stream().noneMatch(name -> creators.contains(name)
                        || recorded.contains(name) && !own.contains(name) && !NULL_SAFETY.contains(name));
    }

    /**
     * @return whether the introspection has an annotation that restricts the parameter of the
     * constructor, and that no parameter of a method has. An annotation that only a parameter of a method
     * has may be another restriction, which a processor of the application takes it for.
     */
    private static boolean hasRestrictionOf(Parameter parameter, List<Parameter> parameters, AnnotationMetadata metadata) {
        Set<String> own = annotationNames(parameter).collect(Collectors.toSet());
        Set<String> others = parameters.stream().flatMap(PropertyAccess::annotationNames).collect(Collectors.toSet());
        return others.stream().allMatch(name -> own.contains(name) || NULL_SAFETY.contains(name))
                && Arrays.stream(parameter.getAnnotations())
                        .filter(annotation -> access(annotation, new HashSet<>()) == Access.RESTRICTED)
                        .map(annotation -> annotation.annotationType().getName())
                        .anyMatch(name -> metadata.getDeclaredAnnotationNames().contains(name) && !others.contains(name));
    }

    /**
     * @return the names of the annotations that make a creator, with those that the introspection has
     * and that are annotated with one, directly or not
     */
    private static Set<String> creators(AnnotationMetadata metadata) {
        Set<String> creators = new HashSet<>();
        Deque<String> pending = new ArrayDeque<>(REPLACED_CREATORS);
        pending.addAll(MAPPED_CREATORS);
        pending.add(CREATOR);
        while (!pending.isEmpty()) {
            String name = pending.poll();
            if (creators.add(name)) {
                pending.addAll(metadata.getAnnotationNamesByStereotype(name));
            }
        }
        return creators;
    }

    private static Stream<String> annotationNames(AnnotatedElement element) {
        return Arrays.stream(element.getAnnotations()).map(annotation -> annotation.annotationType().getName());
    }

    private static List<Method> methodsLike(Constructor<?> constructor) {
        Class<?> type = constructor.getDeclaringClass();
        return Stream.concat(
                Arrays.stream(type.getDeclaredMethods())
                        .filter(method -> Modifier.isStatic(method.getModifiers()) && isLike(method, type, constructor)),
                companions(type).flatMap(companion -> hierarchy(companion).stream()
                        .flatMap(declaring -> Arrays.stream(declaring.getDeclaredMethods()))
                        .filter(method -> isLike(method, companion, constructor)))
        ).toList();
    }

    /**
     * @return whether a method that a class has may create the type of a constructor from the same
     * arguments, of which an introspection has the same types as of those of the constructor
     */
    private static boolean isLike(Method method, Class<?> owner, Constructor<?> constructor) {
        Class<?>[] parameters = KotlinClasses.declared(constructor).getParameterTypes();
        if (Modifier.isPrivate(method.getModifiers()) || method.getParameterCount() != parameters.length) {
            return false;
        }
        Class<?> type = constructor.getDeclaringClass();
        Class<?> returned = method.getReturnType();
        try {
            Class<?> created = resolve(method.getGenericReturnType(), returned, owner);
            if (created == null ? !returned.isAssignableFrom(type) : !type.isAssignableFrom(created)) {
                return false;
            }
            Class<?>[] erased = method.getParameterTypes();
            Type[] declared = method.getGenericParameterTypes();
            return IntStream.range(0, parameters.length).allMatch(i -> isLike(declared[i], erased[i], owner, parameters[i]));
        } catch (TypeNotPresentException _) {
            // a type argument is a missing class
            return true;
        }
    }

    /**
     * @param type      a type of a parameter of a method
     * @param erased    the class that the method has for it
     * @param owner     the class that has the method, or inherits it
     * @param parameter the class of the parameter of a constructor
     * @return whether an introspection may have the class for the type
     */
    private static boolean isLike(Type type, Class<?> erased, Class<?> owner, Class<?> parameter) {
        if (erased.isArray()) {
            if (!parameter.isArray() || parameter.getComponentType().isPrimitive()) {
                return erased == parameter;
            }
            return isLike(type instanceof GenericArrayType array ? array.getGenericComponentType() : erased.getComponentType(),
                    erased.getComponentType(), owner, parameter.getComponentType());
        }
        Class<?> boxed = ReflectionUtils.getWrapperType(parameter);
        Class<?> resolved = resolve(type, erased, owner);
        if (resolved == null) {
            // KSP takes the first bound of a type parameter, which the class of the method may not have
            return erased.isAssignableFrom(boxed) || ((TypeVariable<?>) type).getBounds().length > 1;
        }
        return resolved == parameter
                // a type parameter stands for the class of a primitive
                || resolved != erased && resolved == boxed
                // KSP takes the type that it wraps
                || KotlinClasses.isValue(resolved);
    }

    /**
     * @param type   a type of a method, other than an array
     * @param erased the class that the method has for it
     * @param owner  the class that has the method, or inherits it
     * @return the class that an introspection has for the type: the one that a type parameter of the
     * generic class that declares the method stands for, or {@code null} if that is not known
     */
    private static @Nullable Class<?> resolve(Type type, Class<?> erased, Class<?> owner) {
        if (!(type instanceof TypeVariable<?> variable)) {
            return erased;
        }
        if (!(variable.getGenericDeclaration() instanceof Class<?> declaring)) {
            return variable.getBounds().length > 1 ? null : erased;
        }
        Class<?>[] arguments = GenericTypeUtils.resolveTypeArguments(owner, declaring);
        int index = Arrays.asList(declaring.getTypeParameters()).indexOf(variable);
        return index < arguments.length ? arguments[index] : null;
    }

    /**
     * @param type a type
     * @return the class of the Kotlin companion object of the type, which is in a static field of the
     * name of the class, which is nested in the type
     */
    static Stream<Class<?>> companions(Class<?> type) {
        return Arrays.stream(type.getDeclaredFields())
                .filter(field -> Modifier.isStatic(field.getModifiers())
                        && isNamed(field.getType(), type.getName() + "$" + field.getName()))
                .map(Field::getType);
    }

    private static boolean isNamed(Class<?> type, String name) {
        return type.getName().equals(name);
    }

    /**
     * @param type a type
     * @return the type, its superclasses and its interfaces, and theirs
     */
    static Set<Class<?>> hierarchy(Class<?> type) {
        Set<Class<?>> types = new LinkedHashSet<>();
        Deque<Class<?>> pending = new ArrayDeque<>();
        pending.add(type);
        while (!pending.isEmpty()) {
            Class<?> current = pending.poll();
            if (current == null || current == Object.class || !types.add(current)) {
                continue;
            }
            if (current.getSuperclass() != null) {
                pending.add(current.getSuperclass());
            }
            pending.addAll(Arrays.asList(current.getInterfaces()));
        }
        return types;
    }

    /**
     * @param element a type, a method, a record component or a field
     * @return the access that its annotations set
     */
    static Access access(AnnotatedElement element) {
        Access access = Access.NONE;
        // not those that a class inherits, which are those of its superclass
        for (Annotation annotation : element.getDeclaredAnnotations()) {
            access = access.and(access(annotation, new HashSet<>()));
        }
        return access;
    }

    /**
     * @param annotationType an annotation type, of any kind
     * @return the access that an annotation of the type sets
     */
    static Access access(Class<? extends Annotation> annotationType) {
        return access(annotationType, new HashSet<>());
    }

    private static Access access(Annotation annotation, Set<Class<?>> seen) {
        Class<? extends Annotation> annotationType = annotation.annotationType();
        if (annotationType.getName().equals(AccessRule.SECURED)) {
            return securedAccess(annotation);
        }
        return access(annotationType, seen);
    }

    private static Access securedAccess(Annotation annotation) {
        try {
            Object raw = annotation.annotationType().getMethod("value").invoke(annotation);
            if (raw instanceof String[] values) {
                // may name a rule twice
                List<String> rules = Arrays.asList(values);
                if (!rules.contains(AccessRule.DENY_ALL_RULE) && rules.contains(AccessRule.IS_ANONYMOUS)) {
                    return Access.PERMITTED;
                }
            }
        } catch (NoSuchMethodException | IllegalAccessException | InvocationTargetException e) {
            // treat unreadable @Secured conservatively as restricted
        }
        return Access.RESTRICTED;
    }

    /**
     * @return the access that an annotation, or the annotations it is annotated with, sets
     */
    private static Access access(Class<? extends Annotation> annotationType, Set<Class<?>> seen) {
        String name = annotationType.getName();
        if (name.equals(AccessRule.PERMIT_ALL)) {
            return Access.PERMITTED;
        }
        if (AccessRule.ANNOTATIONS.contains(name)) {
            return Access.RESTRICTED;
        }
        if (name.startsWith("java.lang.annotation.") || !seen.add(annotationType)) {
            return Access.NONE;
        }
        Access access = Access.NONE;
        for (Annotation meta : annotationType.getAnnotations()) {
            access = access.and(access(meta, seen));
        }
        Class<? extends Annotation> repeated = repeated(annotationType);
        return repeated == null ? access : access.and(access(repeated, seen));
    }

    /**
     * @return the annotation that an annotation contains, if it is the one for more than one of it, or
     * {@code null}
     */
    private static @Nullable Class<? extends Annotation> repeated(Class<? extends Annotation> annotationType) {
        for (Method member : annotationType.getDeclaredMethods()) {
            Class<?> contained = member.getReturnType().getComponentType();
            if (member.getName().equals("value") && contained != null && contained.isAnnotation()) {
                Repeatable repeatable = contained.getAnnotation(Repeatable.class);
                return repeatable != null && repeatable.value() == annotationType ? contained.asSubclass(Annotation.class) : null;
            }
        }
        return null;
    }

    /**
     * What the access annotations of an element say: none, everyone, or a restriction, which
     * wins over everyone.
     */
    enum Access {
        NONE, PERMITTED, RESTRICTED;

        Access and(Access other) {
            return this.ordinal() >= other.ordinal() ? this : other;
        }
    }

    /**
     * @param rolesResolver finds the roles of the request's user, or {@code null} if no bean does,
     *                      which denies the property to every user
     * @param environment   the environment of the field
     * @return {@code null} if the user may read the property, or otherwise the result of the
     * field, with the error
     */
    public @Nullable DataFetcherResult<Object> check(@Nullable GraphQLRolesResolver rolesResolver, DataFetchingEnvironment environment) {
        return SecuredDataFetcher.check(rule, rolesResolver, environment);
    }
}
