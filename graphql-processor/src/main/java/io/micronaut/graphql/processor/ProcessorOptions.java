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

import io.micronaut.annotation.processing.visitor.JavaVisitorContext;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

/**
 * Reads the annotation processor options of the compilation. In javac, and in kapt, the options of
 * the visitor context also hold the system properties of the compiler's JVM, which Micronaut sets
 * from the options of every compilation that runs in it, so that one compilation could read the
 * options of another that runs at the same time: only the options passed to the compiler are read.
 * KSP passes its options alone, and Groovy has no other options than the system properties.
 *
 * @since 6.0.0
 */
final class ProcessorOptions {

    private ProcessorOptions() {
    }

    /**
     * @param context the visitor context
     * @param name    the option
     * @return the value of the option passed to the compiler, if any
     */
    static @Nullable String get(VisitorContext context, String name) {
        if (context.getLanguage() == VisitorContext.Language.JAVA) {
            return Javac.get(context, name);
        }
        return context.getOptions().get(name);
    }

    /**
     * Loaded only when the processor runs in javac, which puts Micronaut's Java visitor on the path.
     */
    private static final class Javac {

        private Javac() {
        }

        static @Nullable String get(VisitorContext context, String name) {
            if (context instanceof JavaVisitorContext javaContext) {
                return javaContext.getProcessingEnv().getOptions().get(name);
            }
            return context.getOptions().get(name);
        }
    }
}
