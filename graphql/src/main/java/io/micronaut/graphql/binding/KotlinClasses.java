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

import kotlin.Metadata;
import kotlin.jvm.JvmInline;
import kotlin.jvm.internal.DefaultConstructorMarker;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.util.Arrays;

/**
 * Tells the classes compiled from Kotlin from the others, whether Kotlin is on the classpath or not.
 *
 * @since 6.0.0
 */
final class KotlinClasses {

    /**
     * The class that Kotlin nests in an interface for the methods with a body, and for those that have
     * the annotations of its properties.
     */
    static final String DEFAULT_IMPLS = "$DefaultImpls";

    /**
     * What the name of the method ends with that has the annotations of a property.
     */
    private static final String ANNOTATIONS = "$annotations";

    /**
     * The annotation that the Kotlin compiler puts on every class, or {@code null} without Kotlin.
     */
    private static final @Nullable Class<? extends Annotation> METADATA = metadata();

    /**
     * The annotation of a value class, or {@code null} without Kotlin.
     */
    private static final @Nullable Class<? extends Annotation> VALUE = value();

    /**
     * The last parameter of a constructor that Kotlin adds to a class, or {@code null} without Kotlin.
     */
    private static final @Nullable Class<?> CONSTRUCTOR_MARKER = constructorMarker();

    private KotlinClasses() {
    }

    private static @Nullable Class<? extends Annotation> metadata() {
        try {
            return Metadata.class;
        } catch (NoClassDefFoundError _) {
            return null;
        }
    }

    private static @Nullable Class<? extends Annotation> value() {
        try {
            return JvmInline.class;
        } catch (NoClassDefFoundError _) {
            return null;
        }
    }

    private static @Nullable Class<?> constructorMarker() {
        try {
            return DefaultConstructorMarker.class;
        } catch (NoClassDefFoundError _) {
            return null;
        }
    }

    /**
     * @param type a class
     * @return whether it is a value class, which Kotlin mostly replaces with the type that it wraps, or
     * an array of one
     */
    static boolean isValue(Class<?> type) {
        return VALUE != null && innermost(type).isAnnotationPresent(VALUE);
    }

    /**
     * @param type a class
     * @return the class of the elements of an array, however many dimensions it has, or else the class itself
     */
    static Class<?> innermost(Class<?> type) {
        Class<?> component = type;
        while (component.isArray()) {
            component = component.getComponentType();
        }
        return component;
    }

    /**
     * @param type an interface
     * @return the class that Kotlin nests in it for the annotations of its properties, or {@code null}
     * if it has none
     */
    static @Nullable Class<?> defaultImpls(Class<?> type) {
        return isKotlin(type) ? nestedDefaultImpls(type) : null;
    }

    /**
     * @param type an interface, which may not be compiled from Kotlin
     * @return the class of the name that Kotlin gives the one for the annotations, or {@code null}
     */
    static @Nullable Class<?> nestedDefaultImpls(Class<?> type) {
        try {
            return Class.forName(type.getName() + DEFAULT_IMPLS, false, type.getClassLoader());
        } catch (ClassNotFoundException _) {
            return null;
        }
    }

    /**
     * @param method the name of a method
     * @return the name without what Kotlin adds to it: a hash if a value class is among its types, the
     * name of the module if it is internal, or the word annotations if it is only there for those of a
     * property
     */
    static String nameOf(String method) {
        for (int i = 1; i < method.length(); i++) {
            if (method.charAt(i) == '$' || method.charAt(i) == '-') {
                return method.substring(0, i);
            }
        }
        return method;
    }

    /**
     * @param method the name of a getter, or of the method that has the annotations of its property
     * @return the name of the getter
     */
    static String annotatedBy(String method) {
        return method.endsWith(ANNOTATIONS) ? method.substring(0, method.length() - ANNOTATIONS.length()) : method;
    }

    /**
     * @param method the name of a method
     * @return whether it is only there for the annotations of a property
     */
    static boolean isOfAnnotations(String method) {
        return method.endsWith(ANNOTATIONS);
    }

    /**
     * @param property the name of a property
     * @return the name that Kotlin gives its getter, unless it is told another one
     */
    static String getterOf(String property) {
        if (property.length() > 2 && property.startsWith("is") && !(property.charAt(2) >= 'a' && property.charAt(2) <= 'z')) {
            return property;
        }
        char first = property.charAt(0);
        return "get" + (first >= 'a' && first <= 'z' ? Character.toUpperCase(first) : first) + property.substring(1);
    }

    /**
     * @param constructor a constructor
     * @return the constructor that it calls if Kotlin added it to the class to hide that one, which has
     * a parameter of a value class or is that of a sealed class: the one that it adds has the
     * annotations, and a parameter more. Otherwise the constructor itself
     */
    static <T> Constructor<T> declared(Constructor<T> constructor) {
        Class<?>[] parameters = constructor.getParameterTypes();
        int last = parameters.length - 1;
        if (constructor.isSynthetic() && last >= 0 && parameters[last] == CONSTRUCTOR_MARKER) {
            try {
                return constructor.getDeclaringClass().getDeclaredConstructor(Arrays.copyOf(parameters, last));
            } catch (NoSuchMethodException _) {
                // it is the one for default values
            }
        }
        return constructor;
    }

    /**
     * @param type a class
     * @return whether it is compiled from Kotlin
     */
    static boolean isKotlin(Class<?> type) {
        return METADATA != null && type.isAnnotationPresent(METADATA);
    }
}
