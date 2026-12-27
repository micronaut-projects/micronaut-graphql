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
package io.micronaut.graphql.binding;

import graphql.GraphQL;
import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.BeanDefinition;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The SDL files whose definitions the annotation processor compiled into the classes that the
 * {@link GraphQL} bean of an application is built from. A change to one of them has no effect until
 * its module is compiled again, unlike a change to a file that the application parses. Read in
 * development mode, to tell the two apart. Not for use in application code.
 *
 * @since 6.0.0
 */
@Internal
public final class CompiledSchema {

    /**
     * The classpath path of the directory that the annotation processor reads by default.
     */
    private static final String DEFAULT_ROOT = "graphql";

    private final ClassLoader classLoader;
    private final List<GraphQLModules> modules;
    private final boolean checked;

    private CompiledSchema(ClassLoader classLoader, List<GraphQLModules> modules, boolean checked) {
        this.classLoader = classLoader;
        this.modules = modules;
        this.checked = checked;
    }

    /**
     * @param beanContext the bean context
     * @return the compiled schema that the {@link GraphQL} bean is built from, or empty when the
     * application defines a {@link GraphQL} bean of its own, names the SDL files to parse with
     * {@code graphql.schema.locations}, or has no module that was compiled with SDL files,
     * those generated for a code-first module included
     */
    public static Optional<CompiledSchema> of(BeanContext beanContext) {
        Collection<BeanDefinition<GraphQL>> definitions = beanContext.getBeanDefinitions(GraphQL.class);
        if (!definitions.isEmpty() && definitions.stream().noneMatch(CompiledSchema::isGenerated)) {
            return Optional.empty();
        }
        // none is defined while GraphQL is disabled: the files are compiled all the same, for when it is enabled
        GraphQLSchemaConfiguration configuration = beanContext.findBean(GraphQLSchemaConfiguration.class)
                .orElseGet(GraphQLSchemaConfiguration::new);
        if (!configuration.getLocations().isEmpty()) {
            return Optional.empty();
        }
        List<GraphQLModules> modules = GraphQLModules.load(beanContext.getClassLoader());
        // a code-first module lists the file generated for it: with no file at all, the GraphQL bean parses the default one
        return modules.stream().allMatch(module -> module.files().isEmpty())
                ? Optional.empty()
                : Optional.of(new CompiledSchema(beanContext.getClassLoader(), modules, configuration.isCheckFiles()));
    }

    private static boolean isGenerated(BeanDefinition<GraphQL> definition) {
        return definition.getDeclaringType().filter(GraphQLApiFactory.class::equals).isPresent();
    }

    /**
     * @param path the classpath path of an SDL file
     * @return whether a module was compiled with the file, or would be if it were compiled now, as
     * the file is in its schema directory, or in the default one if the module had no SDL file
     */
    public boolean contains(String path) {
        for (GraphQLModules module : modules) {
            String root = module.root() == null ? DEFAULT_ROOT : module.root();
            if (root.isEmpty() || path.startsWith(root + "/")
                    || module.files().stream().anyMatch(file -> file.path().equals(path))) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return whether an SDL file on the classpath changed, was added or was deleted since its module
     * was compiled
     */
    public boolean isStale() {
        return !SchemaFilesCheck.problems(classLoader, modules).isEmpty();
    }

    /**
     * @param file an SDL file that changed while the application runs
     * @return whether the file was deleted since a module was compiled with it. {@link #isStale()}
     * does not find that of the only file of a module, as an application may be packaged without its
     * SDL files
     */
    public boolean isDeleted(Path file) {
        // a file that exists may be at another path of the classpath than the module lists, as one of src/main/graphql
        return !Files.exists(file) && modules.stream()
                .flatMap(module -> module.files().stream())
                .anyMatch(compiled -> file.endsWith(compiled.path()) && classLoader.getResource(compiled.path()) == null);
    }

    /**
     * @param directory a directory that the annotation processor reads the SDL files of a module from
     * @param file      an SDL file in it that changed while the application runs
     * @return whether no module was compiled with the file as it is now. {@link #isStale()} does not
     * find that of a directory such as {@code src/main/sdl}, whose files are on the classpath, if at
     * all, at another path than the one the module lists
     */
    public boolean isStale(Path directory, Path file) {
        String relative = directory.relativize(file).toString().replace('\\', '/');
        Set<String> paths = modules.stream()
                .map(GraphQLModules::root)
                .filter(Objects::nonNull)
                .map(root -> root.isEmpty() ? relative : root + "/" + relative)
                .collect(Collectors.toSet());
        List<GraphQLModules.SchemaFile> compiled = modules.stream()
                .flatMap(module -> module.files().stream())
                .filter(candidate -> paths.contains(candidate.path()))
                .toList();
        if (Files.isRegularFile(file)) {
            try {
                String sha256 = SchemaFilesCheck.sha256(file);
                return !paths.isEmpty() && compiled.stream().noneMatch(candidate -> candidate.sha256().equals(sha256));
            } catch (UncheckedIOException e) {
                return true;
            }
        }
        return compiled.stream().anyMatch(candidate -> classLoader.getResource(candidate.path()) == null);
    }

    /**
     * @return whether the {@link GraphQL} bean can be created: not when the schema is stale, unless
     * {@value GraphQLSchemaConfiguration#CHECK_FILES_CONFIG} is {@code false}
     */
    public boolean isCreatable() {
        return !checked || !isStale();
    }
}
