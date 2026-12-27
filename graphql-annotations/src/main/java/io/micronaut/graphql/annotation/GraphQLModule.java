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
 * Describes what a module compiled with the GraphQL annotation processor contributes to the
 * schema, for the compilations of the modules that depend on it. The processor generates one
 * class annotated with it in each module, in the package {@value #PACKAGE}, and finds those of
 * the module's dependencies there. Not for use in application code.
 *
 * @since 6.0.0
 */
@Internal
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface GraphQLModule {

    /**
     * The package of the generated classes.
     */
    String PACKAGE = "io.micronaut.graphql.generated";

    /**
     * The prefix of the simple name of a generated class, followed by the module's id.
     */
    String CLASS_PREFIX = "GraphQLModule_";

    /**
     * The classpath directory of the resources of each module, followed by the module's id.
     */
    String RESOURCES = "META-INF/micronaut/graphql/modules/";

    /**
     * @return a description of the module, for messages
     */
    String name();

    /**
     * @return the names of the {@link GraphQLApi} classes of the module, which tell it from another
     * module that is given the same name
     */
    String[] apis() default {};

    /**
     * @return the classpath paths of the module's SDL files
     */
    String[] files() default {};

    /**
     * @return the number of elements of {@link #schema()} that hold each file, in the order of
     * {@link #files()}
     */
    int[] chunks() default {};

    /**
     * @return the content of the SDL files, in the order of {@link #files()}, each split in parts
     * that a class file can hold as constants
     */
    String[] schema() default {};

    /**
     * @return the fields that the resolver methods of the module resolve: {@code Type.field}, or
     * {@code @operation.field} for a field of a root type
     */
    String[] bindings() default {};

    /**
     * @return the Java constants that the module's Java enums bind schema enum values to, as
     * {@code Enum.VALUE=CONSTANT}
     */
    String[] enumValues() default {};
}
