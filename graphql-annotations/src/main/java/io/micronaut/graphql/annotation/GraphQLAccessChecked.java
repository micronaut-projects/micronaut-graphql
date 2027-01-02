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

import io.micronaut.core.annotation.Internal;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks an introspected type that the GraphQL annotation processor checked at compile time: its
 * introspection carries every access annotation of its properties and of its type, including those
 * of the superclasses and interfaces that declare them, so the default property fetcher reads its
 * properties from the introspection alone, without looking for access annotations by reflection.
 * On a resolver method, the processor checked that no access annotation of a supertype of its bean
 * restricts it without applying to it, so the startup of the application does not look for one. The
 * processor adds it, and the types of this library, which has none of these annotations, declare it;
 * not for use in application code.
 *
 * @since 6.0.0
 */
@Internal
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface GraphQLAccessChecked {
}
