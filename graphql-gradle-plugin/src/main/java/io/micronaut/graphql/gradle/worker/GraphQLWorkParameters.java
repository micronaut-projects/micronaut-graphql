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
package io.micronaut.graphql.gradle.worker;

import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkParameters;

/**
 * The parameters of the GraphQL work actions; each action reads the ones it needs.
 *
 * @since 6.0.0
 */
public interface GraphQLWorkParameters extends WorkParameters {

    /**
     * @return the SDL files of the schema
     */
    ConfigurableFileCollection getSchemaFiles();

    /**
     * @return the SDL files of the schema the client operations target
     */
    ConfigurableFileCollection getClientSchemaFiles();

    /**
     * @return the client operation documents
     */
    ConfigurableFileCollection getOperationFiles();

    /**
     * @return the directory the paths in messages and reports are relative to
     */
    DirectoryProperty getBaseDirectory();

    /**
     * @return the report file of the validation
     */
    RegularFileProperty getReportFile();

    /**
     * @return the schema baseline
     */
    RegularFileProperty getBaselineFile();

    /**
     * @return whether breaking changes are allowed
     */
    Property<Boolean> getAllowBreakingChanges();

    /**
     * @return the directory of the diff reports
     */
    DirectoryProperty getReportDirectory();

    /**
     * @return the directory of the generated sources
     */
    DirectoryProperty getOutputDirectory();

    /**
     * @return the package of the generated types
     */
    Property<String> getPackageName();

    /**
     * @return whether to annotate the generated types with {@code @Serdeable}
     */
    Property<Boolean> getSerdeable();

    /**
     * @return the Java types of scalars by scalar name or {@code Type.field}
     */
    MapProperty<String, String> getScalars();

    /**
     * @return the nullability annotation mode ({@code JSPECIFY} or {@code NONE})
     */
    Property<String> getNullability();

    /**
     * @return whether unmapped custom scalars fail generation
     */
    Property<Boolean> getFailOnUnmappedScalars();

    /**
     * @return the client emitter style name
     */
    Property<String> getStyle();

    /**
     * @return the compile classpath searched for {@code META-INF/micronaut/graphql/scalars.properties} descriptors
     */
    ConfigurableFileCollection getScalarsClasspath();
}
