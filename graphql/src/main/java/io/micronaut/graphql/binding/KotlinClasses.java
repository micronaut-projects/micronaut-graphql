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
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;

/**
 * Tells the classes compiled from Kotlin from the others, whether Kotlin is on the classpath or not.
 *
 * @since 6.0.0
 */
final class KotlinClasses {

    /**
     * The annotation that the Kotlin compiler puts on every class, or {@code null} without Kotlin.
     */
    private static final @Nullable Class<? extends Annotation> METADATA = metadata();

    private KotlinClasses() {
    }

    private static @Nullable Class<? extends Annotation> metadata() {
        try {
            return Metadata.class;
        } catch (NoClassDefFoundError _) {
            return null;
        }
    }

    /**
     * @param type a class
     * @return whether it is compiled from Kotlin
     */
    static boolean isKotlin(Class<?> type) {
        return METADATA != null && type.isAnnotationPresent(METADATA);
    }
}
