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
import io.micronaut.aop.Intercepted;
import io.micronaut.aop.InterceptedProxy;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.NativeImageUtils;
import io.micronaut.graphql.annotation.GraphQLAccessChecked;
import io.micronaut.graphql.security.GraphQLRolesResolver;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The access rule of a property that the default property fetcher reads, from the access
 * annotations of the property, or of its type, as for a resolver method and its bean.
 *
 * @since 6.0.0
 */
@Internal
public final class PropertyAccess {

    private static final PropertyAccess DENY_ALL = new PropertyAccess(AccessRule.DENY);
    private static final Set<Class<?>> PROXY_INTERFACES = hierarchy(InterceptedProxy.class);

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
     * and their annotations, by reflection, which a native image may not allow for a class that is
     * not registered for reflection: it then throws a {@link LinkageError}.</p>
     *
     * @param type         the type
     * @param propertyName the name of the property
     * @param checked      the property of the introspection of a supertype whose access annotations,
     *                     and those of its supertypes, are checked otherwise, so that only those that
     *                     the type adds count, or {@code null} if there is none
     * @return whether an access annotation restricts the property
     */
    public static boolean isRestricted(Class<?> type, String propertyName, @Nullable BeanProperty<?, ?> checked) {
        Set<Class<?>> checkedTypes = checked == null ? Set.of() : hierarchy(checked.getDeclaringBean().getBeanType());
        // the supertype need not be registered for reflection, so its introspection tells whether the
        // property has an annotation of its own there, whatever it says
        Access own = checked != null && AccessRule.ofProperty(checked.getAnnotationMetadata(), AnnotationMetadata.EMPTY_METADATA).isPresent()
                ? Access.PERMITTED : Access.NONE;
        Access added = Access.NONE;
        String capitalized = propertyName.isEmpty() ? propertyName
                : Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
        Set<String> accessors = Set.of("get" + capitalized, "is" + capitalized, propertyName);
        Set<Class<?>> hierarchy = hierarchy(type);
        for (Class<?> current : hierarchy) {
            Access declared = declaredAccess(current, propertyName, accessors);
            own = own.and(declared);
            if (!checkedTypes.contains(current)) {
                checkReflection(current, hierarchy);
                added = added.and(declared);
            }
        }
        // the annotation of a property takes precedence over an annotation of the type
        return own != Access.NONE ? added == Access.RESTRICTED
                : hierarchy.stream().anyMatch(current -> !checkedTypes.contains(current) && access(current) == Access.RESTRICTED);
    }

    /**
     * A native image gives a type that is not registered for reflection no members, or not all of
     * them, as if it did not declare them. A proxy that Micronaut generates has no annotations to look
     * for.
     *
     * @throws LinkageError if the members of the type cannot be read
     */
    private static void checkReflection(Class<?> type, Set<Class<?>> hierarchy) {
        if (NativeImageUtils.inImageRuntimeCode() && !type.getName().startsWith("java.") && !isProxy(type)
                && !isRegistered(type, hierarchy)) {
            throw new LinkageError(type.getName() + " is not registered for reflection");
        }
    }

    /**
     * A class has a constructor at least, and an image has those of a class that is registered in
     * any way, with all its other members. Of a superclass of such a class that is not registered
     * itself, it has the methods only; of its interfaces too, which have nothing else to look at. An
     * interface without such a class, as one that only a proxy implements, may be missing itself.
     */
    private static boolean isRegistered(Class<?> type, Set<Class<?>> hierarchy) {
        if (!type.isInterface()) {
            return type.getDeclaredConstructors().length > 0;
        }
        return hierarchy.stream().anyMatch(other -> !isProxy(other)
                && (other.isInterface() ? other.getDeclaredMethods().length > 0 : type.isAssignableFrom(other)));
    }

    /**
     * @return whether the type is a proxy that Micronaut generates, or an interface of Micronaut that
     * only the proxy implements
     */
    private static boolean isProxy(Class<?> type) {
        return Intercepted.class.isAssignableFrom(type) || PROXY_INTERFACES.contains(type);
    }

    /**
     * @return the access of the annotations on the getters, record accessor, field and constructor
     * parameters of a property that a class itself declares
     */
    private static Access declaredAccess(Class<?> type, String propertyName, Set<String> accessors) {
        Access declared = Access.NONE;
        for (Method method : type.getDeclaredMethods()) {
            if (method.getParameterCount() == 0 && accessors.contains(method.getName())) {
                declared = declared.and(access(method));
            }
        }
        if (type.isInterface()) {
            return declared;
        }
        if (type.isRecord()) {
            for (RecordComponent component : recordComponents(type)) {
                if (component.getName().equals(propertyName)) {
                    declared = declared.and(access(component));
                }
            }
        }
        for (Field field : type.getDeclaredFields()) {
            if (field.getName().equals(propertyName)) {
                declared = declared.and(access(field));
            }
        }
        return isRestrictedByConstructor(type, propertyName) ? Access.RESTRICTED : declared;
    }

    /**
     * @return whether an access annotation restricts a parameter of the name of the property in a
     * constructor that a class itself declares: Kotlin gives an annotation of a property in the
     * constructor to the parameter. A restricted parameter whose name is not known may set any
     * property.
     */
    private static boolean isRestrictedByConstructor(Class<?> type, String propertyName) {
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            Parameter[] parameters = constructor.getParameters();
            for (int i = 0; i < parameters.length; i++) {
                if (access(parameters[i]) == Access.RESTRICTED) {
                    String name = parameterName(type, parameters, i);
                    if (name == null || name.equals(propertyName)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * @return the name of a restricted parameter of a constructor, which the class file has only if
     * the compiler was told so, but the introspection of the class always has, or {@code null} if
     * neither tells
     */
    private static @Nullable String parameterName(Class<?> type, Parameter[] parameters, int index) {
        if (parameters[index].isNamePresent()) {
            return parameters[index].getName();
        }
        Argument<?>[] arguments = BeanIntrospector.SHARED.findIntrospection(type)
                .map(BeanIntrospection::getConstructorArguments).orElse(Argument.ZERO_ARGUMENTS);
        return arguments.length == parameters.length
                && of(arguments[index].getAnnotationMetadata(), AnnotationMetadata.EMPTY_METADATA) != null
                ? arguments[index].getName() : null;
    }

    private static RecordComponent[] recordComponents(Class<?> type) {
        try {
            return type.getRecordComponents();
        } catch (Error e) {
            if (NativeImageUtils.inImageRuntimeCode() && !(e instanceof VirtualMachineError)) {
                // an error of its own for a record that is not registered for reflection
                throw new LinkageError("The components of the record " + type.getName() + " are not registered for reflection", e);
            }
            throw e;
        }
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
        return access;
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
