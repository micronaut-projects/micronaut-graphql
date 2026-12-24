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

import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.reflect.ReflectionUtils;
import io.micronaut.graphql.annotation.GraphQLAccessChecked;
import io.micronaut.graphql.binding.PropertyAccess.Access;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.ProxyBeanDefinition;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;

/**
 * Looks for an access annotation that restricts a method that a resolver method overrides, or a
 * superclass or an interface of its bean, and that does not apply to the resolver method, as the
 * annotation is not inherited. The GraphQL annotation processor fails the build for it, and marks
 * the methods that it checked with {@link GraphQLAccessChecked}: only the supertypes of a bean
 * compiled without it are read, by reflection.
 *
 * @since 6.0.0
 */
final class InheritedAccess {

    private static final String NOT_INHERITED = ", as the annotation is not inherited. Put an access annotation on the ";

    private final ExecutableMethod<?, ?> method;
    private final AnnotationMetadata methodMetadata;
    private final AnnotationMetadata beanMetadata;
    private final Class<?> bean;

    private InheritedAccess(BeanDefinition<?> definition, ExecutableMethod<?, ?> method) {
        this.method = method;
        this.methodMetadata = method.getDeclaredMetadata();
        this.beanMetadata = definition.getAnnotationMetadata();
        this.bean = definition instanceof ProxyBeanDefinition<?> proxy ? proxy.getTargetType() : definition.getBeanType();
    }

    /**
     * Fails for a resolver method that an access annotation of a supertype of its bean does not
     * apply to.
     *
     * @param definition the bean
     * @param method     a resolver method of it
     */
    static void check(BeanDefinition<?> definition, ExecutableMethod<?, ?> method) {
        InheritedAccess access = new InheritedAccess(definition, method);
        // an access annotation of the method takes the place of any other
        if (access.methodMetadata.hasAnnotation(GraphQLAccessChecked.class)
                || AccessRule.isPresent(access.methodMetadata.getDeclaredMetadata())) {
            return;
        }
        Set<Class<?>> supertypes = PropertyAccess.hierarchy(access.bean);
        supertypes.remove(access.bean);
        try {
            if (!access.checkMethods(supertypes) && !AccessRule.isPresent(access.beanMetadata.getDeclaredMetadata())) {
                access.checkTypes(supertypes);
            }
        } catch (LinkageError e) {
            throw new ConfigurationException("The access annotations of the superclasses and interfaces of " + access.bean.getName()
                    + ", which its resolver methods may not inherit, cannot be read. Compile the class with the"
                    + " micronaut-graphql-processor annotation processor, or register them for reflection", e);
        }
    }

    /**
     * @return whether an access annotation of the resolver method, or of one that it overrides,
     * takes the place of those of the supertypes
     */
    private boolean checkMethods(Set<Class<?>> supertypes) {
        boolean decided = AccessRule.isPresent(methodMetadata);
        for (Class<?> type : supertypes) {
            for (Method candidate : type.getDeclaredMethods()) {
                Access access = isOverridden(candidate) ? PropertyAccess.access(candidate) : Access.NONE;
                if (access == Access.RESTRICTED && !applies(candidate, methodMetadata)) {
                    throw new ConfigurationException("The access annotation of " + type.getName() + "." + candidate.getName()
                            + ", which the resolver method " + method.getDescription(true) + " of " + bean.getName()
                            + " overrides, does not apply to it" + NOT_INHERITED + "resolver method");
                }
                decided |= access != Access.NONE;
            }
        }
        return decided;
    }

    private void checkTypes(Set<Class<?>> supertypes) {
        for (Class<?> type : supertypes) {
            if (PropertyAccess.access(type) == Access.RESTRICTED && !applies(type, beanMetadata)) {
                throw new ConfigurationException("The access annotation of " + type.getName() + ", which " + bean.getName()
                        + " extends or implements, does not apply to the resolver method " + method.getDescription(true)
                        + NOT_INHERITED + "class or on the method");
            }
        }
    }

    /**
     * @param element  a supertype, or a method of it, that an access annotation restricts
     * @param metadata the annotations of the class or the method that could inherit it
     * @return whether the annotation is among them
     */
    private static boolean applies(AnnotatedElement element, AnnotationMetadata metadata) {
        // Micronaut Security maps the Jakarta annotations to @Secured, which is inherited
        if (metadata.hasAnnotation(AccessRule.SECURED)) {
            return true;
        }
        for (Annotation annotation : element.getAnnotations()) {
            if (PropertyAccess.access(annotation.annotationType()) == Access.RESTRICTED && metadata.hasAnnotation(annotation.annotationType())) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param candidate a method of a supertype of the bean
     * @return whether the resolver method overrides or implements it
     */
    private boolean isOverridden(Method candidate) {
        Class<?>[] parameters = candidate.getParameterTypes();
        Class<?>[] arguments = method.getArgumentTypes();
        if (!candidate.getName().equals(method.getMethodName()) || parameters.length != arguments.length
                || Modifier.isStatic(candidate.getModifiers()) || !isInheritable(candidate, method.getDeclaringType())) {
            return false;
        }
        if (Arrays.equals(parameters, arguments)) {
            return true;
        }
        for (int i = 0; i < parameters.length; i++) {
            if (!parameters[i].isAssignableFrom(ReflectionUtils.getWrapperType(arguments[i]))) {
                return false;
            }
        }
        // a method of a generic type is overridden through a bridge method; any other method with
        // its parameters is an overload of the resolver method
        for (Class<?> type = bean; type != null; type = type.getSuperclass()) {
            Method implementation = ReflectionUtils.getDeclaredMethod(type, candidate.getName(), parameters).orElse(null);
            if (implementation != null) {
                return implementation.isBridge();
            }
        }
        return false;
    }

    /**
     * @param candidate a method of a supertype of a class
     * @param type      the class
     * @return whether a method of the class with the same signature overrides it: a method without a
     * modifier is overridden within its package only, or by way of a method there that is
     */
    private static boolean isInheritable(Method candidate, Class<?> type) {
        int modifiers = candidate.getModifiers();
        if (Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers)) {
            return true;
        }
        Class<?> declaring = candidate.getDeclaringClass();
        if (Modifier.isPrivate(modifiers) || isSamePackage(declaring, type)) {
            return !Modifier.isPrivate(modifiers);
        }
        for (Class<?> between = type.getSuperclass(); between != null && between != declaring; between = between.getSuperclass()) {
            Method overriding = isSamePackage(declaring, between)
                    ? ReflectionUtils.getDeclaredMethod(between, candidate.getName(), candidate.getParameterTypes()).orElse(null) : null;
            if (overriding != null && isInheritable(overriding, type)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSamePackage(Class<?> one, Class<?> other) {
        return one.getPackageName().equals(other.getPackageName()) && one.getClassLoader() == other.getClassLoader();
    }
}
