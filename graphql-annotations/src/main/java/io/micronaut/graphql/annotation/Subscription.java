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
package io.micronaut.graphql.annotation;

import io.micronaut.context.annotation.Executable;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Binds a method to a field of the subscription type.
 *
 * <p>The field name is the annotation value or, when that is empty, the method name.
 * Method parameters bind to the field's arguments by name, see {@link Argument}.</p>
 *
 * <p>The method returns a {@code org.reactivestreams.Publisher}, a
 * {@code java.util.concurrent.Flow.Publisher} or a Kotlin {@code Flow}.</p>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD})
@Executable
public @interface Subscription {

    /**
     * @return the field name, or empty to use the method name
     */
    String value() default "";
}
