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
import io.micronaut.context.annotation.AliasFor;
import io.micronaut.core.annotation.AccessorsStyle;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Creator;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.BeanConstructor;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.reflect.ClassUtils;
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
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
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

    private final @Nullable PropertyAccess other;

    private PropertyAccess(AccessRule rule) {
        this(rule, null);
    }

    /**
     * @param other another rule that applies too
     */
    private PropertyAccess(AccessRule rule, @Nullable PropertyAccess other) {
        this.rule = rule;
        this.other = other;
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
     * The rule of a property that an introspection reads, which decides it alone if the GraphQL annotation
     * processor checked at compile time that the introspection carries every access annotation of the type.
     * Otherwise:
     *
     * <ul>
     * <li>That of the property's own access annotations takes precedence if it is the one of what is read,
     * even if it permits everyone, such as {@code @Secured("isAnonymous()")}. The introspection has annotations
     * of other elements, too, such as the setter: their rule does not replace the one of the type, so that both
     * apply.</li>
     * <li>If an access annotation that the introspection does not carry restricts the property, such as one that
     * a getter declares in an interface, or one of a constructor parameter in Kotlin, nobody may read it, unless
     * its rule is the same as one that applies.</li>
     * </ul>
     *
     * @param introspection the introspection
     * @param property      a property of it
     * @param lookup        finds a rule that denies every user if an access annotation that the introspection
     *                      may not carry restricts the property
     * @return the rule, or {@code null} if everyone may read the property
     */
    public static @Nullable PropertyAccess of(BeanIntrospection<?> introspection, BeanProperty<?, ?> property,
                                              Supplier<@Nullable PropertyAccess> lookup) {
        AnnotationMetadata type = introspection.getAnnotationMetadata();
        PropertyAccess access = of(property.getAnnotationMetadata(), type);
        if (isChecked(introspection)) {
            return access;
        }
        AccessRule own = AccessRule.ofProperty(property.getAnnotationMetadata(), AnnotationMetadata.EMPTY_METADATA).orElse(null);
        if (own != null && isOfRead(introspection, property.getName(), own)) {
            return access;
        }
        PropertyAccess ofType = of(AnnotationMetadata.EMPTY_METADATA, type);
        PropertyAccess found = isRestrictedOtherwise(introspection, property.getName(), own, ofType) ? lookup.get() : null;
        if (found != null) {
            return found;
        }
        if (own == null) {
            return ofType;
        }
        return ofType == null ? access : new PropertyAccess(own, ofType);
    }

    /**
     * @param own the rule that the introspection has for the property
     * @return whether it is the one of what the introspection reads. If the members of the type name a missing
     * class, or a native image does not have them, it is not known to be
     */
    private static boolean isOfRead(BeanIntrospection<?> introspection, String propertyName, AccessRule own) {
        Class<?> type = introspection.getBeanType();
        try {
            return ifRegistered(() -> {
                Set<Class<?>> hierarchy = hierarchy(type);
                Property read = new Property(propertyName, styledGetters(hierarchy, propertyName, introspection), introspection, false, Set.of());
                return new IntrospectedProperty(type, hierarchy, read, introspection).hasRule(own, isOfConstructor(introspection, propertyName, own));
            }, false);
        } catch (LinkageError e) {
            return false;
        }
    }

    /**
     * @param own    the rule that the introspection has for the property, or {@code null}
     * @param ofType the one that it has for the type, or {@code null} if everyone may read it
     * @return whether another rule than these restricts the property, or this is not known
     */
    private static boolean isRestrictedOtherwise(BeanIntrospection<?> introspection, String propertyName, @Nullable AccessRule own, @Nullable PropertyAccess ofType) {
        Set<AccessRule> applied = new HashSet<>();
        if (own != null && !own.permitAll()) {
            applied.add(own);
        }
        if (ofType != null) {
            applied.add(ofType.rule);
        }
        AccessRule ofConstructor = ofConstructor(introspection, propertyName);
        if (ofConstructor != null && !ofConstructor.permitAll() && !applied.contains(ofConstructor)) {
            return true;
        }
        Class<?> type = introspection.getBeanType();
        try {
            if (NativeImageUtils.inImageRuntimeCode()) {
                ImageAccessAnnotations.check();
            }
            Set<Class<?>> hierarchy = hierarchy(type);
            Property property = new Property(propertyName, styledGetters(hierarchy, propertyName, introspection), introspection, false, applied);
            return hierarchy.stream().anyMatch(current -> isRestrictedBy(current, property))
                    || ofType == null && hasRestriction(hierarchy.stream(), applied);
        } catch (LinkageError e) {
            return true;
        }
    }

    /**
     * @param introspection an introspection
     * @param propertyName  the name of a property of it
     * @return whether an access annotation restricts the constructor parameter of the same name as the
     * property, which the property does not have itself: Kotlin gives an annotation of a property in the
     * constructor to the parameter
     */
    public static boolean isRestrictedByConstructor(BeanIntrospection<?> introspection, String propertyName) {
        AccessRule rule = ofConstructor(introspection, propertyName);
        return rule != null && !rule.permitAll();
    }

    /**
     * @return whether a class of Kotlin has the annotation of a property on the constructor parameter that it is
     * declared as, and not on its getter
     */
    private static boolean isOfConstructor(BeanIntrospection<?> introspection, String propertyName, AccessRule own) {
        return KotlinClasses.isKotlin(introspection.getBeanType()) && own.equals(ofConstructor(introspection, propertyName));
    }

    /**
     * @return whether the annotation processor has checked that an introspection has the access annotations of
     * what it reads: the one that it has seen, unlike one that another class makes for the type
     */
    private static boolean isChecked(BeanIntrospection<?> introspection) {
        return introspection.hasDeclaredAnnotation(GraphQLAccessChecked.class) && IntrospectedProperty.isOfType(introspection);
    }

    /**
     * @return the rule of the constructor parameter of the same name as the property, or {@code null}
     */
    private static @Nullable AccessRule ofConstructor(BeanIntrospection<?> introspection, String propertyName) {
        for (Argument<?> argument : introspection.getConstructorArguments()) {
            if (argument.getName().equals(propertyName)) {
                return AccessRule.ofProperty(argument.getAnnotationMetadata(), AnnotationMetadata.EMPTY_METADATA).orElse(null);
            }
        }
        return null;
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
        // the rule of that property, or of the supertype, applies anyway
        PropertyAccess applied = checked == null ? null : of(checked.getAnnotationMetadata(), checked.getDeclaringBean().getAnnotationMetadata());
        Property property = property(type, hierarchy, propertyName, checked == null ? null : checked.getDeclaringBean(),
                applied == null ? Set.of() : Set.of(applied.rule));
        Set<Class<?>> checkedTypes = checked == null ? Set.of() : hierarchy(checked.getDeclaringBean().getBeanType());
        List<Class<?>> added = hierarchy.stream().filter(current -> !checkedTypes.contains(current)).toList();
        return added.stream().anyMatch(current -> isRestrictedBy(current, property))
                // the annotation of a property takes precedence over an annotation of the type
                || hasRestriction(added.stream(), property.applied())
                        && !(checked != null && isOfRead(type, hierarchy, property, checked, added))
                        && !PropertyPermission.isPermitted(type, hierarchy, property);
    }

    /**
     * @param checked the property of the introspection of a supertype
     * @param added   the types of the hierarchy that the supertype does not have
     * @return whether the introspection has an access annotation for the property, whatever it says, and has
     * it from what it reads from an object of the type, which may override the getter
     */
    private static boolean isOfRead(Class<?> type, Set<Class<?>> hierarchy, Property property, BeanProperty<?, ?> checked, List<Class<?>> added) {
        BeanIntrospection<?> introspection = checked.getDeclaringBean();
        return AccessRule.ofProperty(checked.getAnnotationMetadata(), AnnotationMetadata.EMPTY_METADATA)
                .filter(rule -> ifRegistered(() -> {
                    IntrospectedProperty read = new IntrospectedProperty(type, hierarchy, property, introspection);
                    return isChecked(introspection) && !read.isOf(added)
                            || read.hasRule(rule, isOfConstructor(introspection, property.name(), rule));
                }, false)).isPresent();
    }

    /**
     * @param inherited the introspection of a supertype that the property is read through, or {@code null}
     * @param applied   the rules that apply anyway
     */
    private static Property property(Class<?> type, Set<Class<?>> hierarchy, String name, @Nullable BeanIntrospection<?> inherited, Set<AccessRule> applied) {
        BeanIntrospection<?> reader = inherited != null ? inherited : BeanIntrospector.SHARED.findIntrospection(type)
                .filter(introspection -> introspection.getProperty(name).isPresent()).orElse(null);
        Property property = new Property(name, styledGetters(hierarchy, name, reader), reader, false, applied);
        boolean called = hierarchy.stream()
                .flatMap(current -> ifRegistered(() -> declaredGetters(current, property).toList(), List.<Method>of()).stream())
                .anyMatch(getter -> isCalled(getter, type, property));
        return new Property(name, property.styled(), reader, called, applied);
    }

    /**
     * @param reader the introspection that reads the property, or {@code null}
     * @return the names of the methods that read a property in the introspection of a type that sets
     * other prefixes than {@code get}, or that may, as another class that it is made for may set them, too
     */
    private static Set<String> styledGetters(Set<Class<?>> hierarchy, String propertyName, @Nullable BeanIntrospection<?> reader) {
        Set<String> getters = hierarchy.stream()
                .flatMap(type -> annotations(type, AccessorsStyle.class))
                .flatMap(style -> Arrays.stream(style.readPrefixes()))
                .map(prefix -> prefix.isEmpty() ? propertyName : prefix + capitalize(propertyName))
                .collect(Collectors.toCollection(HashSet::new));
        if (reader != null && !IntrospectedProperty.isOfType(reader)) {
            Class<?> propertyType = reader.getProperty(propertyName).<Class<?>>map(BeanProperty::getType).orElse(Object.class);
            List<Method> named = hierarchy.stream()
                    .flatMap(type -> Arrays.stream(type.getDeclaredMethods()))
                    .filter(method -> method.getParameterCount() == 0 && !Modifier.isPrivate(method.getModifiers())
                            && (method.getName().endsWith(propertyName) || method.getName().endsWith(capitalize(propertyName)))).toList();
            List<Method> typed = named.stream()
                    .filter(method -> propertyType.isAssignableFrom(method.getReturnType()) || method.getReturnType().isAssignableFrom(propertyType)).toList();
            // the type of a property may be that of its setter, which a getter may not have
            (typed.isEmpty() ? named : typed).forEach(method -> getters.add(method.getName()));
        }
        return getters;
    }

    /**
     * @return the annotations of a type of one kind that the type has, or inherits, directly or as annotations of others
     */
    static <A extends Annotation> Stream<A> annotations(Class<?> type, Class<A> annotationType) {
        Set<Annotation> annotations = new LinkedHashSet<>();
        Deque<Annotation> pending = new ArrayDeque<>(Arrays.asList(type.getAnnotations()));
        while (!pending.isEmpty()) {
            Annotation annotation = pending.poll();
            if (annotations.add(annotation)) {
                pending.addAll(Arrays.asList(annotation.annotationType().getAnnotations()));
            }
        }
        return annotations.stream().filter(annotationType::isInstance).map(annotationType::cast);
    }

    static String capitalize(String name) {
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
    static Set<String> getters(String name, boolean kotlin) {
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
    static boolean isReadBy(Set<String> getters, Class<?> type, Field field, boolean kotlin) {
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
    private static boolean isRestrictedBy(Class<?> type, Property property) {
        return ifRegistered(() -> {
            if (hasRestriction(declaredGetters(type, property), property.applied())) {
                return true;
            }
            if (type.isInterface() && property.isOfInstance()) {
                // a class has the constants of an interface as fields, which are not read then
                return false;
            }
            boolean kotlin = KotlinClasses.isKotlin(type);
            Set<String> getters = getters(property.name(), kotlin);
            List<Field> fields = Arrays.stream(type.getDeclaredFields()).filter(field -> isReadBy(getters, type, field, kotlin)).toList();
            return type.isRecord() && hasRestriction(Arrays.stream(recordComponents(type))
                            .filter(component -> isReadBy(getters, component.getName())), property.applied())
                    || hasRestriction(fields.stream(), property.applied())
                    || kotlin && fields.stream().anyMatch(field -> !isOfCompanion(type, field) && isRestrictedByRenamedGetter(type, property, field))
                    || kotlin && !property.isOfInstance() && isRestrictedByCompanion(type, property, fields)
                    || isRestrictedByConstructor(type, getters, property.applied());
        }, false);
    }

    /**
     * @param applied the rules that apply anyway
     */
    private static boolean hasRestriction(Stream<? extends AnnotatedElement> elements, Set<AccessRule> applied) {
        return elements.anyMatch(element -> isRestricted(element, applied));
    }

    private static boolean isRestricted(AnnotatedElement element, Set<AccessRule> applied) {
        if (access(element) != Access.RESTRICTED) {
            return false;
        }
        AccessRule rule = applied.isEmpty() ? null : DeclaredRule.of(Arrays.asList(element.getDeclaredAnnotations()));
        return rule == null || !applied.contains(rule);
    }

    /**
     * @return the methods that may read a property and that a class itself declares, and those that have
     * the annotations of the property in Kotlin
     */
    static Stream<Method> declaredGetters(Class<?> type, Property property) {
        boolean kotlin = KotlinClasses.isKotlin(type);
        Stream<Class<?>> annotated = type.isInterface()
                ? ifRegistered(() -> Stream.ofNullable(KotlinClasses.defaultImpls(type)), Stream.empty()) : Stream.empty();
        List<Method> methods = Stream.concat(Stream.of(type), annotated)
                .flatMap(declaring -> Arrays.stream(declaring.getDeclaredMethods()))
                .filter(method -> mayRead(method, property))
                .toList();
        // GraphQL Java reads a property content with Content(), and, without any of these, with getcontent()
        Set<String> names = getters(property.name(), kotlin);
        names.add(capitalize(property.name()));
        names.addAll(property.styled());
        List<Method> getters = methods.stream().filter(method -> isNamed(method, names, kotlin)).toList();
        Set<String> others = Set.of("get" + property.name(), "is" + property.name());
        return getters.isEmpty() ? methods.stream().filter(method -> isNamed(method, others, kotlin)) : getters.stream();
    }

    /**
     * @return whether a method may read a property, if it has the name of a getter of it, or has the
     * annotations of a property in Kotlin. GraphQL Java calls one that returns nothing, too, unlike an
     * introspection, but not a static one of the name of the property, which may be that of a field
     */
    private static boolean mayRead(Method method, Property property) {
        String name = method.getName();
        if (!isGetter(method) || KotlinClasses.isOfAnnotations(name)) {
            return isGetter(method);
        }
        if (Modifier.isStatic(method.getModifiers()) && (name.equals(property.name()) || name.equals(capitalize(property.name())))) {
            return declaredField(method.getDeclaringClass(), property.name()) != null;
        }
        return method.getReturnType() != void.class || !property.introspected();
    }

    /**
     * @param getter   a method that may read a property
     * @param type     the type of the object
     * @param property the property
     * @return whether GraphQL Java calls it, or another public one, rather than read a field, whatever the
     * type of the property is in the schema, and also in a native image: {@code getContent()} or
     * {@code content()}, which it finds in something public. It calls {@code isContent()} only for a Boolean
     * there
     */
    private static boolean isCalled(Method getter, Class<?> type, Property property) {
        if (!isOfInstance(getter) || property.introspected()) {
            return false;
        }
        String name = getter.getName();
        boolean found = Modifier.isPublic(type.getModifiers()) || Modifier.isPublic(getter.getDeclaringClass().getModifiers());
        return found && (name.equals(property.getter()) || name.equals(property.name()) && getter.getParameterCount() == 0);
    }

    /**
     * @return whether a method is public and is called on an instance
     */
    static boolean isOfInstance(Method method) {
        return Modifier.isPublic(method.getModifiers()) && !Modifier.isStatic(method.getModifiers());
    }

    static @Nullable Field declaredField(Class<?> type, String name) {
        return Arrays.stream(type.getDeclaredFields()).filter(field -> field.getName().equals(name)).findFirst().orElse(null);
    }

    /**
     * @param declaring the class that declares the property: that of its field, or its companion object
     * @return whether an access annotation restricts a method of a Kotlin class that may be the getter of
     * a property with another name, which {@code @JvmName} gives it, and nothing tells at run time: one
     * that returns the type of its field, if the property has no getter by its own name, and that is not
     * the one that Kotlin gives another property. GraphQL Java reads the field then
     */
    private static boolean isRestrictedByRenamedGetter(Class<?> declaring, Property property, Field field) {
        Method[] methods = declaring.getDeclaredMethods();
        if (!mayHaveGetter(field, methods)) {
            return false;
        }
        List<Method> candidates = Arrays.stream(methods)
                .filter(method -> method.getParameterCount() == 0 && method.getReturnType() == field.getType()).toList();
        Set<String> getter = Set.of(KotlinClasses.getterOf(KotlinClasses.nameOf(field.getName())));
        // a function of the name of the property is not its getter, but what is read if it can be called
        if (candidates.stream().anyMatch(method -> isNamed(method, getter, true) || isOfInstance(method) && method.getName().equals(property.name()))) {
            return false;
        }
        Set<String> names = candidates.stream().map(method -> KotlinClasses.nameOf(method.getName())).collect(Collectors.toSet());
        for (Field other : field.getDeclaringClass().getDeclaredFields()) {
            if (!other.equals(field) && other.getType() == field.getType()) {
                names.remove(KotlinClasses.getterOf(other.getName()));
            }
        }
        return hasRestriction(Arrays.stream(methods).filter(method -> method.getParameterCount() == 0 && isNamed(method, names, true)), property.applied());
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
     * @param fields the fields of a Kotlin class that a property may be read from
     * @return whether an access annotation restricts a property of its companion object, or that object,
     * as the class itself has the field, or a static getter, without the annotations of either
     */
    private static boolean isRestrictedByCompanion(Class<?> type, Property property, List<Field> fields) {
        List<Field> ofCompanion = fields.stream().filter(field -> isOfCompanion(type, field)).toList();
        if (ofCompanion.isEmpty() && declaredGetters(type, property)
                .noneMatch(getter -> Modifier.isStatic(getter.getModifiers()) && !KotlinClasses.isOfAnnotations(getter.getName()))) {
            return false;
        }
        return companions(type).anyMatch(companion -> hasRestriction(hierarchy(companion).stream()
                        .flatMap(declaring -> Stream.concat(Stream.of(declaring), declaredGetters(declaring, property))), property.applied())
                || ofCompanion.stream().anyMatch(field -> isRestrictedByRenamedGetter(companion, property, field)));
    }

    /**
     * @return whether a field of a class is that of a property of its Kotlin companion object
     */
    static boolean isOfCompanion(Class<?> type, Field field) {
        return Modifier.isStatic(field.getModifiers()) && companions(type).findAny().isPresent();
    }

    /**
     * @param lookup    looks at the members of a class
     * @param otherwise the result if the class is not registered in a native image, as it has no access
     *                  annotation then
     */
    static <T extends @Nullable Object> T ifRegistered(Supplier<T> lookup, T otherwise) {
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
    private static boolean isRestrictedByConstructor(Class<?> type, Set<String> getters, Set<AccessRule> applied) {
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            Parameter[] parameters = constructor.getParameters();
            for (int i = 0; i < parameters.length; i++) {
                if (isRestricted(parameters[i], applied)) {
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
                        .filter(annotation -> access(annotation) == Access.RESTRICTED)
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
            access = access.and(access(annotation));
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

    /**
     * @return the access that an annotation sets: one that restricts may have a value that permits everyone
     */
    static Access access(Annotation annotation) {
        Access access = access(annotation.annotationType());
        AccessRule rule = access == Access.RESTRICTED ? DeclaredRule.of(List.of(annotation)) : null;
        return rule != null && rule.permitAll() ? Access.PERMITTED : access;
    }

    /**
     * @param alias          an alias of a member of an annotation
     * @param annotationType the type of that annotation
     * @return the access that the annotation that it is for sets
     */
    static Access access(AliasFor alias, Class<? extends Annotation> annotationType) {
        return aliased(alias, annotationType, new HashSet<>());
    }

    /**
     * Adds an annotation type and those that it is annotated with.
     */
    static void addTypes(Class<? extends Annotation> annotationType, Set<Class<?>> types) {
        if (types.add(annotationType)) {
            for (Annotation meta : annotationType.getAnnotations()) {
                addTypes(meta.annotationType(), types);
            }
            Class<? extends Annotation> repeated = repeated(annotationType);
            if (repeated != null) {
                addTypes(repeated, types);
            }
        }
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
            access = access.and(access(meta.annotationType(), seen));
        }
        for (Method member : annotationType.getDeclaredMethods()) {
            for (AliasFor alias : DeclaredRule.aliases(member).toList()) {
                access = access.and(aliased(alias, annotationType, seen));
            }
        }
        Class<? extends Annotation> repeated = repeated(annotationType);
        return repeated == null ? access : access.and(access(repeated, seen));
    }

    /**
     * @return the access that an annotation sets with a member of another one, unless its value permits everyone
     */
    private static Access aliased(AliasFor alias, Class<? extends Annotation> annotationType, Set<Class<?>> seen) {
        String target = DeclaredRule.target(alias);
        if (AccessRule.ANNOTATIONS.contains(target)) {
            return Access.RESTRICTED;
        }
        Class<?> type = alias.annotation() == Annotation.class
                ? ClassUtils.forName(target, annotationType.getClassLoader()).orElse(null) : alias.annotation();
        return type != null && type.isAnnotation() ? access(type.asSubclass(Annotation.class), seen) : Access.NONE;
    }

    /**
     * @return the annotation that an annotation contains, if it is the one for more than one of it, or
     * {@code null}
     */
    static @Nullable Class<? extends Annotation> repeated(Class<? extends Annotation> annotationType) {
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
        DataFetcherResult<Object> denied = SecuredDataFetcher.check(rule, rolesResolver, environment);
        return denied == null && other != null ? other.check(rolesResolver, environment) : denied;
    }

    /**
     * A property that is looked for.
     *
     * @param name   its name
     * @param styled the names of its getters if the type sets other prefixes than {@code get}
     * @param reader the introspection that reads it, or {@code null} if GraphQL Java does
     * @param called whether GraphQL Java calls a public getter for sure, rather than read a field
     * @param applied the rules that apply anyway, so that one that is the same does not restrict it
     */
    record Property(String name, Set<String> styled, @Nullable BeanIntrospection<?> reader, boolean called, Set<AccessRule> applied) {

        /**
         * @return whether an introspection reads it, rather than GraphQL Java
         */
        boolean introspected() {
            return reader != null;
        }

        /**
         * @return whether it is read from the object for sure: an introspection has nothing static
         */
        boolean isOfInstance() {
            return called || introspected();
        }

        /**
         * @return the name of the getter that GraphQL Java calls for a property of any type
         */
        String getter() {
            return "get" + capitalize(name);
        }
    }
}
