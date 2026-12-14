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

import org.gradle.api.Action;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.Directory;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;

import javax.inject.Inject;

/**
 * The {@code graphql} extension of the {@code io.micronaut.graphql} plugin.
 *
 * @since 6.0.0
 */
public abstract class GraphQLExtension {

    /**
     * The default path of the SDL file the annotation processor generates for a code-first schema, relative to
     * the classes directory.
     */
    public static final String DEFAULT_GENERATED_SCHEMA_PATH = "META-INF/graphql/schema.graphqls";

    private final GraphQLClientExtension client;
    private FileCollection defaultSchemaFiles;

    /**
     * @param objects the object factory
     */
    @Inject
    public GraphQLExtension(ObjectFactory objects) {
        client = objects.newInstance(GraphQLClientExtension.class);
    }

    /**
     * @return the SDL files of the schema, by default the {@code .graphqls}, {@code .gqls} and {@code .graphql}
     * files of {@code src/main/resources/graphql}; use {@code setFrom} to replace them, or {@link #codeFirst()}
     */
    public abstract ConfigurableFileCollection getSchemaFiles();

    /**
     * @return the client operation documents, by default the {@code .graphql} and {@code .gql} files of
     * {@code src/main/graphql}
     */
    public abstract ConfigurableFileCollection getOperationFiles();

    /**
     * @return the schema baseline, by default {@code graphql/schema-baseline.graphqls}
     */
    public abstract RegularFileProperty getBaselineFile();

    /**
     * @return whether {@code graphqlDiff} passes despite breaking changes, by default {@code false}
     */
    public abstract Property<Boolean> getAllowBreakingChanges();

    /**
     * @return the directory of the reports, by default {@code build/reports/graphql}
     */
    public abstract DirectoryProperty getReportsDirectory();

    /**
     * @return the directory the Java compiler writes classes and annotation processor resources to, by
     * default the destination of {@code compileJava}; {@link #codeFirst()} reads the generated schema from it
     */
    public abstract DirectoryProperty getClassesDirectory();

    /**
     * @return the path of the SDL file the annotation processor generates for a code-first schema, relative
     * to the classes directory, by default {@value #DEFAULT_GENERATED_SCHEMA_PATH}
     */
    public abstract Property<String> getGeneratedSchemaPath();

    /**
     * @return the client generation settings
     */
    public GraphQLClientExtension getClient() {
        return client;
    }

    /**
     * Configures the client generation.
     *
     * @param action the configuration
     */
    public void client(Action<? super GraphQLClientExtension> action) {
        action.execute(client);
    }

    /**
     * Reads the schema from the SDL file the annotation processor generates from the {@code @GraphQLApi}
     * classes of the project ({@link #getGeneratedSchemaPath()} in {@link #getClassesDirectory()}), so the
     * tasks that read the schema run after {@code compileJava}. The client generation keeps reading
     * {@code src/main/resources/graphql}, because the sources it generates are compiled by
     * {@code compileJava}: set {@code client.schemaFiles} to the schema of the API the client calls.
     */
    public void codeFirst() {
        getSchemaFiles().setFrom(getClassesDirectory().zip(getGeneratedSchemaPath(), Directory::file));
        if (defaultSchemaFiles != null) {
            client.getSchemaFiles().setFrom(defaultSchemaFiles);
        }
    }

    /**
     * Sets the default schema files, which the client generation keeps in code-first mode.
     *
     * @param files the default schema files
     */
    void setDefaultSchemaFiles(FileCollection files) {
        this.defaultSchemaFiles = files;
    }
}
