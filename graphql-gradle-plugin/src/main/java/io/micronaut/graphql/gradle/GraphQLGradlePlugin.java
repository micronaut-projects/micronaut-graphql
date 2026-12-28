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

import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.artifacts.Configuration;
import org.gradle.api.artifacts.Dependency;
import org.gradle.api.artifacts.FileCollectionDependency;
import org.gradle.api.artifacts.ProjectDependency;
import org.gradle.api.attributes.LibraryElements;
import org.gradle.api.file.ConfigurableFileTree;
import org.gradle.api.file.Directory;
import org.gradle.api.file.FileCollection;
import org.gradle.api.file.ProjectLayout;
import org.gradle.api.plugins.GroovyPlugin;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.tasks.SourceSetContainer;
import org.gradle.api.tasks.TaskContainer;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.compile.GroovyCompile;
import org.gradle.api.tasks.compile.JavaCompile;
import org.gradle.language.base.plugins.LifecycleBasePlugin;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * The {@code io.micronaut.graphql} Gradle plugin. It adds the {@code graphql} extension and the tasks:
 * <ul>
 *     <li>{@code graphqlValidate}: validates the schema, and the client operations against the client schema,
 *     run by {@code check}</li>
 *     <li>{@code graphqlDiff}: compares the schema with the baseline and fails on breaking changes, run by
 *     {@code check} when the baseline exists</li>
 *     <li>{@code graphqlUpdateBaseline}: writes the baseline from the current schema</li>
 *     <li>{@code graphqlGenerateClient}: generates Java records for the client operations, a source directory
 *     of the {@code main} source set</li>
 * </ul>
 * <p>The tasks run the generator in a worker whose class loader holds the {@code graphqlGenerator}
 * configuration, which holds {@code io.micronaut.graphql:micronaut-graphql-generator} of the version of the
 * plugin, resolved from the repositories of the project, unless it declares that module, files or a project.</p>
 *
 * @since 6.0.0
 */
public final class GraphQLGradlePlugin implements Plugin<Project> {

    /**
     * The name of the extension.
     */
    public static final String EXTENSION_NAME = "graphql";

    /**
     * The name of the validation task.
     */
    public static final String VALIDATE_TASK = "graphqlValidate";

    /**
     * The name of the diff task.
     */
    public static final String DIFF_TASK = "graphqlDiff";

    /**
     * The name of the baseline update task.
     */
    public static final String UPDATE_BASELINE_TASK = "graphqlUpdateBaseline";

    /**
     * The name of the client generation task.
     */
    public static final String GENERATE_CLIENT_TASK = "graphqlGenerateClient";

    /**
     * The name of the configuration of the generator class path.
     */
    public static final String GENERATOR_CONFIGURATION = "graphqlGenerator";

    private static final String GROUP = "graphql";
    private static final String GENERATOR_GROUP = "io.micronaut.graphql";
    private static final String GENERATOR_MODULE = "micronaut-graphql-generator";
    private static final String DEFAULT_PACKAGE = "graphql.client";
    private static final String MODULE_OPTION = "-Amicronaut.graphql.module=";

    /**
     * Applies the plugin.
     *
     * @param project the project
     */
    @Override
    public void apply(Project project) {
        ProjectLayout layout = project.getLayout();
        GraphQLExtension extension = project.getExtensions().create(EXTENSION_NAME, GraphQLExtension.class);
        Dependency defaultGenerator = project.getDependencies().create(GENERATOR_GROUP + ":" + GENERATOR_MODULE + ":" + pluginVersion());
        Configuration generator = project.getConfigurations().create(GENERATOR_CONFIGURATION, configuration -> {
            configuration.setCanBeConsumed(false);
            configuration.setCanBeResolved(true);
            configuration.setVisible(false);
            configuration.setDescription("The class path of the Micronaut GraphQL generator that the graphql tasks run.");
            // unlike defaultDependencies, keeps the generator when only other dependencies, such as GraphQL Java, are declared
            configuration.withDependencies(dependencies -> {
                if (dependencies.stream().noneMatch(GraphQLGradlePlugin::providesGenerator)) {
                    dependencies.add(defaultGenerator);
                }
            });
        });
        ConfigurableFileTree defaultSchemaFiles = project.fileTree(layout.getProjectDirectory().dir("src/main/resources/graphql"),
            tree -> tree.include(List.of("**/*.graphqls", "**/*.gqls", "**/*.graphql")));
        extension.getSchemaFiles().from(defaultSchemaFiles);
        extension.setDefaultSchemaFiles(defaultSchemaFiles);
        extension.getOperationFiles().from(project.fileTree(layout.getProjectDirectory().dir("src/main/graphql"),
            tree -> tree.include(List.of("**/*.graphql", "**/*.gql"))));
        extension.getBaselineFile().convention(layout.getProjectDirectory().file("graphql/schema-baseline.graphqls"));
        extension.getAllowBreakingChanges().convention(false);
        extension.getReportsDirectory().convention(layout.getBuildDirectory().dir("reports/graphql"));
        extension.getGeneratedSchemaPath().convention(extension.getModuleId().map(GraphQLExtension::generatedSchemaPath)
            .orElse(GraphQLExtension.DEFAULT_GENERATED_SCHEMA_PATH));
        GraphQLClientExtension client = extension.getClient();
        client.getSchemaFiles().from(extension.getSchemaFiles());
        client.getPackageName().convention(DEFAULT_PACKAGE);
        client.getSerdeable().convention(true);
        client.getScalars().convention(Map.of());
        client.getNullability().convention("JSPECIFY");
        client.getFailOnUnmappedScalars().convention(false);
        client.getStyle().convention("records");
        client.getOutputDirectory().convention(layout.getBuildDirectory().dir("generated/sources/graphql-client"));

        TaskContainer tasks = project.getTasks();
        Directory projectDirectory = layout.getProjectDirectory();
        tasks.withType(AbstractGraphQLTask.class).configureEach(task -> task.getGeneratorClasspath().from(generator));
        TaskProvider<GraphQLValidateTask> validate = tasks.register(VALIDATE_TASK, GraphQLValidateTask.class, task -> {
            task.setGroup(GROUP);
            task.setDescription("Validates the GraphQL schema, and the client operations against the client schema.");
            task.getSchemaFiles().from(extension.getSchemaFiles());
            task.getClientSchemaFiles().from(client.getSchemaFiles());
            task.getOperationFiles().from(extension.getOperationFiles());
            task.getBaseDirectory().convention(projectDirectory);
            task.getReportFile().convention(extension.getReportsDirectory().file("validation.txt"));
        });
        TaskProvider<GraphQLDiffTask> diff = tasks.register(DIFF_TASK, GraphQLDiffTask.class, task -> {
            task.setGroup(GROUP);
            task.setDescription("Compares the GraphQL schema with the baseline and fails on breaking changes.");
            task.getSchemaFiles().from(extension.getSchemaFiles());
            task.getBaselineFile().convention(extension.getBaselineFile());
            task.getAllowBreakingChanges().convention(extension.getAllowBreakingChanges());
            task.getBaseDirectory().convention(projectDirectory);
            task.getReportDirectory().convention(extension.getReportsDirectory().dir("diff"));
        });
        tasks.register(UPDATE_BASELINE_TASK, GraphQLUpdateBaselineTask.class, task -> {
            task.setGroup(GROUP);
            task.setDescription("Writes the GraphQL schema baseline from the current schema.");
            task.getSchemaFiles().from(extension.getSchemaFiles());
            task.getBaselineFile().convention(extension.getBaselineFile());
            task.getBaseDirectory().convention(projectDirectory);
        });
        TaskProvider<GraphQLGenerateClientTask> generateClient = tasks.register(GENERATE_CLIENT_TASK, GraphQLGenerateClientTask.class, task -> {
            task.setGroup(GROUP);
            task.setDescription("Generates Java records for the GraphQL client operations.");
            task.getSchemaFiles().from(client.getSchemaFiles());
            task.getOperationFiles().from(extension.getOperationFiles());
            task.getPackageName().convention(client.getPackageName());
            task.getSerdeable().convention(client.getSerdeable());
            task.getScalars().convention(client.getScalars());
            task.getNullability().convention(client.getNullability());
            task.getFailOnUnmappedScalars().convention(client.getFailOnUnmappedScalars());
            task.getStyle().convention(client.getStyle());
            task.getOutputDirectory().convention(client.getOutputDirectory());
            task.getBaseDirectory().convention(projectDirectory);
        });

        project.getPlugins().withType(LifecycleBasePlugin.class, ignored ->
            tasks.named(LifecycleBasePlugin.CHECK_TASK_NAME).configure(check -> check.dependsOn(validate, diff)));
        project.getPlugins().withType(JavaPlugin.class, ignored -> {
            TaskProvider<JavaCompile> compileJava = tasks.named(JavaPlugin.COMPILE_JAVA_TASK_NAME, JavaCompile.class);
            extension.getClassesDirectories().from(compileJava.flatMap(JavaCompile::getDestinationDirectory));
            extension.getModuleId().convention(project.getProviders().provider(() -> moduleOption(compileJava.get().getOptions().getCompilerArgs())));
            SourceSetContainer sourceSets = project.getExtensions().getByType(SourceSetContainer.class);
            sourceSets.named("main", main -> {
                main.getJava().srcDir(generateClient.flatMap(GraphQLGenerateClientTask::getOutputDirectory));
                generateClient.configure(task -> task.getScalarsClasspath()
                    .from(withResources(project, main.getCompileClasspathConfigurationName())));
            });
        });
        project.getPlugins().withType(GroovyPlugin.class, ignored -> extension.getClassesDirectories()
            .from(tasks.named("compileGroovy", GroovyCompile.class).flatMap(GroovyCompile::getDestinationDirectory)));
        // the KSP and kapt plugins are not on the class path of this plugin: their outputs are wired by path, and
        // through their task only when it exists (KSP does not create kspKotlin without processors in the ksp configuration)
        project.getPluginManager().withPlugin("com.google.devtools.ksp", ignored -> extension.getClassesDirectories()
            .from(project.files(layout.getBuildDirectory().dir("generated/ksp/main/resources")).builtBy(tasks.named("kspKotlin"::equals))));
        project.getPluginManager().withPlugin("org.jetbrains.kotlin.kapt", ignored -> extension.getClassesDirectories()
            .from(project.files(layout.getBuildDirectory().dir("tmp/kapt3/classes/main")).builtBy(tasks.named("kaptKotlin"::equals))));
    }

    /**
     * @return the files of a compile class path with the JAR file of each project that it depends on: the
     * compilation takes the directory of its classes, which its resources are not in
     */
    private static FileCollection withResources(Project project, String classpath) {
        return project.getConfigurations().getByName(classpath).getIncoming()
            .artifactView(view -> view.getAttributes().attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE,
                project.getObjects().named(LibraryElements.class, LibraryElements.JAR)))
            .getFiles();
    }

    /**
     * @return whether a dependency of the generator configuration replaces the default generator: the generator
     * module itself, or files and projects, which may hold it
     */
    private static boolean providesGenerator(Dependency dependency) {
        return dependency instanceof FileCollectionDependency
            || dependency instanceof ProjectDependency
            || GENERATOR_GROUP.equals(dependency.getGroup()) && GENERATOR_MODULE.equals(dependency.getName());
    }

    private static @Nullable String moduleOption(List<String> compilerArgs) {
        for (String arg : compilerArgs) {
            if (arg.startsWith(MODULE_OPTION) && arg.length() > MODULE_OPTION.length()) {
                return arg.substring(MODULE_OPTION.length());
            }
        }
        return null;
    }

    private static String pluginVersion() {
        try (InputStream in = GraphQLGradlePlugin.class.getResourceAsStream("/META-INF/micronaut-graphql-gradle-plugin.properties")) {
            if (in == null) {
                throw new IllegalStateException("The version resource of the Micronaut GraphQL plugin is missing");
            }
            Properties properties = new Properties();
            properties.load(in);
            return properties.getProperty("version");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
