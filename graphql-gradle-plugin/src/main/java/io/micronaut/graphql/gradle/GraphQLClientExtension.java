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
package io.micronaut.graphql.gradle;

import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;

/**
 * The client generation settings of the {@code graphql} extension.
 *
 * @since 6.0.0
 */
public abstract class GraphQLClientExtension {

    /**
     * @return the SDL files of the schema the operations target, by default the {@code schemaFiles} of the
     * {@code graphql} extension
     */
    public abstract ConfigurableFileCollection getSchemaFiles();

    /**
     * @return the package of the generated types, by default {@code graphql.client}
     */
    public abstract Property<String> getPackageName();

    /**
     * @return whether to annotate the generated types with {@code @Serdeable}, by default {@code false};
     * the project then needs {@code micronaut-serde-jackson} on its compile classpath
     */
    public abstract Property<Boolean> getSerdeable();

    /**
     * @return the Java types of scalars by scalar name or {@code Type.field}, overriding classpath
     * {@code META-INF/micronaut/graphql/scalars.properties} descriptors and the defaults ({@code ID} and
     * {@code String} to {@code String}, {@code Int} to {@code Integer}, {@code Float} to {@code Double},
     * {@code Boolean} to {@code Boolean}); scalars without mapping are generated as {@code Object} unless
     * {@link #getFailOnUnmappedScalars()} is {@code true}
     */
    public abstract MapProperty<String, String> getScalars();

    /**
     * @return the nullability annotation mode ({@code JSPECIFY} or {@code NONE}), by default {@code JSPECIFY}
     */
    public abstract Property<String> getNullability();

    /**
     * @return whether an unmapped custom scalar fails generation instead of emitting {@code Object} with a
     * warning, by default {@code false}
     */
    public abstract Property<Boolean> getFailOnUnmappedScalars();

    /**
     * @return the {@code ClientEmitter} style name, by default {@code records}
     */
    public abstract Property<String> getStyle();

    /**
     * @return the directory of the generated sources, by default
     * {@code build/generated/sources/graphql-client}
     */
    public abstract DirectoryProperty getOutputDirectory();
}
