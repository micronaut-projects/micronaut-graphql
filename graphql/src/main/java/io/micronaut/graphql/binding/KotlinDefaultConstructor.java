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

import io.micronaut.core.type.Argument;
import kotlin.jvm.internal.DefaultConstructorMarker;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Constructor;

/**
 * The synthetic constructor of a Kotlin class that applies the defaults of the parameters that a
 * bit mask marks as omitted, and only those. Only a Kotlin class has one; the processor registers
 * the constructors of each input type for native images.
 *
 * @param <T> the Kotlin class
 * @since 6.0.0
 */
final class KotlinDefaultConstructor<T> {

    private final Constructor<T> constructor;
    private final int maskCount;

    private KotlinDefaultConstructor(Constructor<T> constructor, int maskCount) {
        this.constructor = constructor;
        this.maskCount = maskCount;
    }

    /**
     * @param type       a class
     * @param parameters the parameters of its constructor
     * @param <T>        the class
     * @return the synthetic constructor that applies the defaults of the parameters, or
     * {@code null} if there is none, as the class is not a Kotlin class or no parameter has a default.
     * The constructors of any other class are not looked up, as nothing registers them for a native
     * image, which can fail for such a lookup
     */
    @SuppressWarnings("unchecked")
    static <T> @Nullable KotlinDefaultConstructor<T> find(Class<T> type, Argument<?>[] parameters) {
        if (parameters.length == 0 || !KotlinClasses.isKotlin(type)) {
            return null;
        }
        int maskCount = ((parameters.length - 1) / Integer.SIZE) + 1;
        for (Constructor<?> constructor : type.getDeclaredConstructors()) {
            if (constructor.isSynthetic() && appliesDefaults(constructor.getParameterTypes(), parameters, maskCount)) {
                return constructor.trySetAccessible()
                        ? new KotlinDefaultConstructor<>((Constructor<T>) constructor, maskCount)
                        : null;
            }
        }
        return null;
    }

    /**
     * @return whether the types are those of the parameters, followed by the bit masks and the
     * marker that tells the constructor from another
     */
    private static boolean appliesDefaults(Class<?>[] types, Argument<?>[] parameters, int maskCount) {
        if (types.length != parameters.length + maskCount + 1) {
            return false;
        }
        for (int i = 0; i < parameters.length; i++) {
            if (!types[i].equals(parameters[i].getType())) {
                return false;
            }
        }
        for (int i = 0; i < maskCount; i++) {
            if (types[parameters.length + i] != int.class) {
                return false;
            }
        }
        // last, as this needs Kotlin, which is optional: a class with such a constructor has it
        return types[types.length - 1] == DefaultConstructorMarker.class;
    }

    /**
     * @return the bit masks of a call, which mark no parameter as omitted
     */
    int[] newMasks() {
        return new int[maskCount];
    }

    /**
     * Marks a parameter as omitted.
     *
     * @param masks the bit masks of a call, or {@code null} for a class without such a constructor
     * @param index the index of the parameter
     */
    static void omit(int @Nullable [] masks, int index) {
        if (masks != null) {
            masks[index / Integer.SIZE] |= (1 << (index % Integer.SIZE));
        }
    }

    /**
     * @param arguments the arguments, with any value of its type for an omitted parameter
     * @param masks     the bit masks of the call
     * @return the instance
     */
    T instantiate(Object[] arguments, int[] masks) {
        Object[] full = new Object[arguments.length + masks.length + 1];
        System.arraycopy(arguments, 0, full, 0, arguments.length);
        for (int i = 0; i < masks.length; i++) {
            full[arguments.length + i] = masks[i];
        }
        full[full.length - 1] = null; // DefaultConstructorMarker
        try {
            return constructor.newInstance(full);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Failed to instantiate Kotlin input " + constructor.getDeclaringClass().getName() + " with default parameters", e);
        }
    }
}
