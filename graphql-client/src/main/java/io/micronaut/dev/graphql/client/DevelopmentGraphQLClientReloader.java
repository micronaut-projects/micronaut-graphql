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
package io.micronaut.dev.graphql.client;

import io.micronaut.context.BeanContext;
import io.micronaut.context.WatchableBeanContext;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.DevelopmentActive;
import io.micronaut.context.watch.ReloadingConfigurationWatcher;
import io.micronaut.context.watch.ResourceChange;
import io.micronaut.context.reload.ResourceKind;
import io.micronaut.core.annotation.Internal;
import io.micronaut.dev.DevRuntime;
import io.micronaut.dev.graphql.compile.ChangedFilesCompiler;
import io.micronaut.graphql.client.GraphQLClientConfiguration;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.graphql.client.interceptor.PreparedOperation;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.qualifiers.Qualifiers;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Has the development runtime compile the application again when a file of its {@link GraphQLClient} interfaces changes:
 * a document that an operation names, or the schema that the documents are validated against. The annotation processor
 * compiles the documents into the clients, and the runtime compiles sources only, so nothing else would: the files are
 * resources to it. It exists only in development mode, when the development runtime runs the application.
 *
 * <p>The runtime restarts the application when a client changed, and reports a document that is not valid as it reports a
 * source that does not compile. When it does not compile the clients, as when the build tool does, a changed document is
 * found by its hash, which the processor recorded, and a warning says that the module must be compiled.</p>
 *
 * <p>A change of the configuration under {@code graphql.client} asks for a restart: a client copies some of it when it is
 * first used, and creating the client again would end the subscriptions it holds, as a restart does.</p>
 *
 * @author graemerocher
 * @since 6.0.0
 */
@Internal
@Context
@DevelopmentActive
@Requires(classes = DevRuntime.class)
@Requires(beans = DevRuntime.class)
final class DevelopmentGraphQLClientReloader {

    private static final Logger LOG = LoggerFactory.getLogger(DevelopmentGraphQLClientReloader.class);

    /**
     * The extensions of a document, in the order in which the annotation processor looks for its file.
     */
    private static final List<String> DOCUMENT_EXTENSIONS = List.of(".graphql", ".gql");

    /**
     * The extensions of the schema files that the annotation processor reads of a directory: a schema file that a client
     * names may have any other.
     */
    private static final List<String> SCHEMA_EXTENSIONS = List.of(".graphqls", ".gqls");

    /**
     * The directory of the GraphQL client files in a resource root, which the annotation processor reads by default.
     */
    private static final String DEFAULT_DIRECTORY = "graphql-client";

    /**
     * The processor option that names another directory, absolute or relative to the project directory.
     */
    private static final String DIRECTORY_OPTION = "micronaut.graphql.client.dir";

    /**
     * How many symbolic links to a file that is gone are followed: they may lead to each other.
     */
    private static final int MAX_LINKS = 8;

    private final BeanContext beanContext;
    private final ChangedFilesCompiler compiler;
    private final Path projectDir;
    /**
     * The resource roots of every kind, as the watches tell them.
     */
    private final Set<Path> roots = ConcurrentHashMap.newKeySet();

    /**
     * @param beanContext The context, watched when it can be
     * @param runtime The development runtime
     */
    DevelopmentGraphQLClientReloader(BeanContext beanContext, DevRuntime runtime) {
        this.beanContext = beanContext;
        this.projectDir = runtime.manifest().projectDir().toAbsolutePath().normalize();
        this.compiler = new ChangedFilesCompiler(runtime, "GraphQL client files",
            (context, files) -> warnIfStale(files, directories(), clients(context)));
        if (beanContext instanceof WatchableBeanContext watchable) {
            if (!clients(beanContext).isEmpty()) {
                // every file, as a client may name a schema of any extension, in a resource root of any kind
                for (ResourceKind kind : ResourceKind.values()) {
                    watchable.resources(kind).watch(this::onChange);
                }
            }
            watchable.configuration(GraphQLClientConfiguration.PREFIX).watchReloading(_ -> {
                LOG.debug("The configuration of the GraphQL clients changed: a restart applies it");
                return ReloadingConfigurationWatcher.Outcome.REQUIRES_RESTART;
            });
        }
    }

    private void onChange(ResourceChange change) {
        roots.addAll(change.roots());
        if (change.initial() || change.isEmpty()) {
            return;
        }
        Collection<BeanDefinition<Object>> clients = clients(beanContext);
        if (clients.isEmpty()) {
            return;
        }
        Set<Path> directories = directories();
        List<Path> files = Stream.concat(change.changed().stream(), change.removed().stream())
            .filter(file -> isClientFile(file, directories, clients))
            .toList();
        if (!files.isEmpty()) {
            LOG.info("Compiling the application again for the GraphQL client files {}, which are compiled into its clients", files);
            compiler.compile(files);
        }
    }

    private static Collection<BeanDefinition<Object>> clients(BeanContext context) {
        return context.getBeanDefinitions(Qualifiers.byStereotype(GraphQLClient.class));
    }

    /**
     * @return The directories that the annotation processor may have read the files of the clients from
     */
    private Set<Path> directories() {
        Set<Path> directories = compiler.directories(DIRECTORY_OPTION);
        // of every root, not only those of the file that changed: a client may name a file of another root
        roots.forEach(root -> directories.add(root.resolve(DEFAULT_DIRECTORY).normalize()));
        return directories;
    }

    /**
     * @return Whether the annotation processor reads the file for a client: a file of the directory of the client files,
     * or one outside it, or of another extension, that a client names
     */
    private boolean isClientFile(Path file, Set<Path> directories, Collection<BeanDefinition<Object>> clients) {
        for (Path directory : directories) {
            if (file.startsWith(directory) && (hasExtension(file, DOCUMENT_EXTENSIONS) || hasExtension(file, SCHEMA_EXTENSIONS))) {
                return true;
            }
            for (BeanDefinition<Object> client : clients) {
                if (isSchema(file, directory, projectDir, client) || client.getExecutableMethods().stream()
                        .anyMatch(method -> isDocument(file, directory, documentName(method)))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSchema(Path file, Path directory, Path projectDir, BeanDefinition<Object> client) {
        String name = client.stringValue(GraphQLClient.class, "schema").orElse("").strip();
        if (name.isEmpty()) {
            return false;
        }
        // confined as the annotation processor confines it, which does not follow symbolic links for that
        Path root = directory.toAbsolutePath().normalize();
        Path boundary = root.startsWith(projectDir) ? projectDir : root;
        Path schema = root.resolve(name).normalize();
        return schema.startsWith(boundary) && (isSchema(file, schema) || isSchema(realPath(file), realPath(schema)));
    }

    /**
     * @return Whether the file is the schema of a client, which is a file, or the schema files of a directory
     */
    private static boolean isSchema(Path file, Path schema) {
        return file.equals(schema) || file.startsWith(schema) && hasExtension(file, SCHEMA_EXTENSIONS);
    }

    /**
     * @return The path with its symbolic links followed. That of a file that was deleted, or of a link to one, is found by
     * the closest directory that is still there
     */
    private static Path realPath(Path path) {
        return realPath(path, MAX_LINKS);
    }

    private static Path realPath(Path path, int links) {
        Path absolute = path.toAbsolutePath();
        try {
            return absolute.toRealPath();
        } catch (IOException _) {
            Path directory = absolute.getParent();
            if (directory == null) {
                return absolute;
            }
            // the links of the directory are followed first: the parent of a linked one is that of where it leads to
            Path real = realPath(directory, links).resolve(absolute.getFileName()).normalize();
            if (links > 0 && Files.isSymbolicLink(real)) {
                try {
                    // the file that it leads to was deleted
                    return realPath(real.resolveSibling(Files.readSymbolicLink(real)), links - 1);
                } catch (IOException _) {
                    // deleted since
                    return real;
                }
            }
            return real;
        }
    }

    /**
     * @return Whether a changed file is the one that a client names, which may be a symbolic link to it
     */
    private static boolean isSameFile(Path file, Path named) {
        return file.equals(named) || realPath(file).equals(realPath(named));
    }

    private static boolean hasExtension(Path file, List<String> extensions) {
        Path fileName = file.getFileName();
        if (fileName == null) {
            return false;
        }
        String name = fileName.toString();
        return extensions.stream().anyMatch(name::endsWith);
    }

    private static void warnIfStale(List<Path> files, Set<Path> directories, Collection<BeanDefinition<Object>> clients) {
        List<Path> stale = files.stream().filter(file -> isStale(file, directories, clients)).toList();
        if (!stale.isEmpty()) {
            LOG.warn("The GraphQL documents {} are compiled into the clients of the application by the annotation processor, and the"
                + " development runtime did not compile their module: the clients keep sending the documents they were compiled with."
                + " Compile the module with the build tool, with the directory of the GraphQL client files declared as an input of the"
                + " compilation", stale);
        }
    }

    /**
     * @return Whether the file decides the document of an operation, and that is not the one the operation was compiled
     * with. A file that another hides does not: the annotation processor reads {@code book.graphql} rather than
     * {@code book.gql}
     */
    private static boolean isStale(Path file, Set<Path> directories, Collection<BeanDefinition<Object>> clients) {
        for (BeanDefinition<Object> client : clients) {
            for (ExecutableMethod<Object, ?> method : client.getExecutableMethods()) {
                String name = documentName(method);
                // the document that is sent has another hash when the processor added the type name to it
                String compiled = method.stringValue(PreparedOperation.class, "sourceSha256").filter(hash -> !hash.isEmpty())
                    .or(() -> method.stringValue(PreparedOperation.class, "sha256")).orElse("");
                if (!compiled.isEmpty() && directories.stream()
                        .anyMatch(directory -> isDocument(file, directory, name) && !isHidden(file, directory, name)
                            && !compiled.equals(sha256(document(directory, name))))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * @return The name of the document file of an operation, or an empty string if it gives its document inline
     */
    private static String documentName(ExecutableMethod<Object, ?> method) {
        return method.stringValue(GraphQLOperation.class, "documentName").orElse("").strip();
    }

    private static boolean isDocument(Path file, Path directory, String name) {
        return !name.isEmpty() && documents(directory, name).anyMatch(document -> isSameFile(file, document));
    }

    private static boolean isHidden(Path file, Path directory, String name) {
        return documents(directory, name).takeWhile(document -> !isSameFile(file, document)).anyMatch(Files::isRegularFile);
    }

    /**
     * @return The file that the annotation processor reads the document from, or null if there is none
     */
    private static @Nullable Path document(Path directory, String name) {
        return documents(directory, name).filter(Files::isRegularFile).findFirst().orElse(null);
    }

    private static Stream<Path> documents(Path directory, String name) {
        return DOCUMENT_EXTENSIONS.stream().map(extension -> directory.resolve(name + extension).normalize());
    }

    private static String sha256(@Nullable Path file) {
        if (file == null) {
            // deleted: not the document that was compiled
            return "";
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (IOException _) {
            // deleted since it was found
            return "";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
