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

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares GraphQL scalar mappings contributed by a library so the GraphQL annotation processor
 * discovers them from the compile classpath in code-first mode across Java, Kotlin (KSP and kapt)
 * and Groovy.
 *
 * <p>Place a public class or interface annotated with {@code @GraphQLScalars} in the package
 * {@value #PACKAGE}, with entries of the form {@code fully.qualified.JavaType=ScalarName}:</p>
 *
 * <pre>{@code
 * package io.micronaut.graphql.scalars;
 *
 * import io.micronaut.graphql.annotation.GraphQLScalars;
 *
 * @GraphQLScalars({
 *     "java.net.URI=Url",
 *     "java.time.Duration=Duration"
 * })
 * public final class ExtendedScalarsDescriptor {
 * }
 * }</pre>
 *
 * <p>Build tools that run outside the compiler (such as {@code graphql-generator}) can also
 * read {@code META-INF/micronaut/graphql/scalars.properties}. Precedence is:
 * {@link GraphQLScalar} &gt; {@code -Amicronaut.graphql.schema.scalars} &gt;
 * {@code META-INF/micronaut/graphql/scalars.properties} &gt; {@code @GraphQLScalars} &gt;
 * built-in mappings.</p>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RetentionPolicy.CLASS)
@Target(ElementType.TYPE)
public @interface GraphQLScalars {

    /**
     * The package scanned by the annotation processor for {@link GraphQLScalars} descriptors.
     */
    String PACKAGE = "io.micronaut.graphql.scalars";

    /**
     * @return scalar mappings of the form {@code fully.qualified.JavaType=ScalarName}
     */
    String[] value();
}
