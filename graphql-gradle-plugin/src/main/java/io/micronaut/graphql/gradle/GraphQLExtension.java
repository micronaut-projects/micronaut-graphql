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
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.jspecify.annotations.Nullable;

import javax.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * The {@code graphql} extension of the {@code io.micronaut.graphql} plugin.
 *
 * @since 6.0.0
 */
public abstract class GraphQLExtension {

    /**
     * The directory, relative to a class output directory, under which the annotation processor writes the
     * schema it generates for a code-first module: {@code <module>/schema.graphqls}, where the directory is
     * named after the module id.
     */
    public static final String GENERATED_SCHEMAS_DIRECTORY = "META-INF/micronaut/graphql/generated/";

    /**
     * The default pattern of the generated schema, which matches the schema of any module id.
     */
    public static final String DEFAULT_GENERATED_SCHEMA_PATH = GENERATED_SCHEMAS_DIRECTORY + "*/schema.graphqls";

    private final ObjectFactory objects;
    private final GraphQLClientExtension client;
    private @Nullable FileCollection defaultSchemaFiles;

    /**
     * @param objects the object factory
     */
    @Inject
    public GraphQLExtension(ObjectFactory objects) {
        this.objects = objects;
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
     * @return the directories the annotation processor writes its resources to, which {@link #codeFirst()}
     * searches for the generated schema: the destination of {@code compileJava}, plus the one of
     * {@code compileGroovy} with the {@code groovy} plugin, the KSP resources with the
     * {@code com.google.devtools.ksp} plugin and the kapt classes with the {@code org.jetbrains.kotlin.kapt}
     * plugin, built by {@code kspKotlin} and {@code kaptKotlin} when the project has these tasks
     */
    public abstract ConfigurableFileCollection getClassesDirectories();

    /**
     * @return the id of the module whose generated schema {@link #codeFirst()} reads: the value of the
     * {@code micronaut.graphql.module} annotation processor option, which the plugin reads from the compiler
     * arguments of {@code compileJava}; unset, any module's schema is read
     */
    public abstract Property<String> getModuleId();

    /**
     * @return the pattern of the generated schema relative to the classes directories, by default
     * {@code META-INF/micronaut/graphql/generated/<module>/schema.graphqls} when the module id is known, where
     * the annotation processor names the directory after it, else {@value #DEFAULT_GENERATED_SCHEMA_PATH}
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
     * classes of the project ({@link #getGeneratedSchemaPath()} in {@link #getClassesDirectories()}), so the
     * tasks that read the schema run after the compilation. The client generation keeps reading
     * {@code src/main/resources/graphql}, because the sources it generates are compiled by
     * {@code compileJava}: set {@code client.schemaFiles} to the schema of the API the client calls, before or
     * after calling this method, which keeps the client schema files set explicitly.
     */
    public void codeFirst() {
        FileCollection directories = getClassesDirectories();
        Provider<String> pattern = getGeneratedSchemaPath();
        ConfigurableFileCollection generated = objects.fileCollection();
        generated.from(pattern.map(path -> directories.getAsFileTree().matching(filter -> filter.include(path))));
        generated.builtBy(directories);
        // the client reads the schema files of the extension unless set otherwise: it keeps the default ones
        // instead of the generated schema, and the files given explicitly, which may be another API's schema
        ConfigurableFileCollection schemaFiles = getSchemaFiles();
        List<Object> clientSchemaFiles = new ArrayList<>(client.getSchemaFiles().getFrom());
        if (defaultSchemaFiles != null && clientSchemaFiles.contains(schemaFiles)) {
            clientSchemaFiles.replaceAll(files -> files == schemaFiles ? defaultSchemaFiles : files);
            client.getSchemaFiles().setFrom(clientSchemaFiles);
        }
        schemaFiles.setFrom(generated);
    }

    /**
     * Sets the default schema files, which the client generation keeps in code-first mode.
     *
     * @param files the default schema files
     */
    void setDefaultSchemaFiles(FileCollection files) {
        this.defaultSchemaFiles = files;
    }

    /**
     * @param moduleId the id of a module, as given to the annotation processor
     * @return the path of the schema the annotation processor generates for the module
     */
    static String generatedSchemaPath(String moduleId) {
        return GENERATED_SCHEMAS_DIRECTORY + generatedSchemaDirectory(moduleId) + "/schema.graphqls";
    }

    /**
     * @param moduleId the id of a module, as given to the annotation processor
     * @return the name of the directory that the annotation processor writes the schema of the module to: the id,
     * if it has only ASCII letters and digits, and otherwise the id with an underscore for each other character
     * and the start of its digest, as the {@code ModuleWriter} of the processor names it, which is not on the
     * class path of the plugin
     */
    private static String generatedSchemaDirectory(String moduleId) {
        StringBuilder name = new StringBuilder();
        boolean replaced = false;
        for (char c : moduleId.toCharArray()) {
            boolean kept = Character.isLetterOrDigit(c) && c < 128;
            name.append(kept ? c : '_');
            replaced |= !kept;
        }
        return replaced ? name + "_" + digest(moduleId, 4) : name.toString();
    }

    private static String digest(String text, int bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
