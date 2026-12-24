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
import io.micronaut.context.watch.ResourceChange;
import io.micronaut.context.reload.ResourceKind;
import io.micronaut.core.annotation.Internal;
import io.micronaut.dev.DevRuntime;
import io.micronaut.dev.manifest.DevManifest;
import io.micronaut.dev.compile.SourceKind;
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
import java.time.Duration;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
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
     * The compiler option that names another directory, absolute or relative to the project directory.
     */
    private static final String DIRECTORY_OPTION = "-Amicronaut.graphql.client.dir=";

    /**
     * How often to look whether a compilation that failed was recovered from.
     */
    private static final Duration RECOVERY_INTERVAL = Duration.ofMillis(200);

    private final BeanContext beanContext;
    private final DevRuntime runtime;
    /**
     * The resource roots of every kind, as the watches tell them.
     */
    private final Set<Path> roots = ConcurrentHashMap.newKeySet();
    /**
     * The files changed that were not checked since: those of every change that shares a compilation, and those of the
     * compilations that failed. It guards the two fields below.
     */
    private final Set<Path> changed = new LinkedHashSet<>();
    /**
     * Whether a compilation is asked for that has not started, which takes every file changed until it does.
     */
    private boolean requested;
    /**
     * How many compilations started.
     */
    private int compilations;

    /**
     * @param beanContext The context, watched when it can be
     * @param runtime The development runtime
     */
    DevelopmentGraphQLClientReloader(BeanContext beanContext, DevRuntime runtime) {
        this.beanContext = beanContext;
        this.runtime = runtime;
        if (beanContext instanceof WatchableBeanContext watchable) {
            // every file, as a client may name a schema of any extension, in a resource root of any kind
            for (ResourceKind kind : ResourceKind.values()) {
                watchable.resources(kind).watch(this::onChange);
            }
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
            compile(files);
        }
    }

    private static Collection<BeanDefinition<Object>> clients(BeanContext context) {
        return context.getBeanDefinitions(Qualifiers.byStereotype(GraphQLClient.class));
    }

    /**
     * @return The directories that the annotation processor may have read the files of the clients from
     */
    private Set<Path> directories() {
        Set<Path> directories = new LinkedHashSet<>();
        DevManifest manifest = runtime.manifest();
        for (SourceKind kind : SourceKind.values()) {
            for (String option : manifest.compileOptions(kind)) {
                if (option.startsWith(DIRECTORY_OPTION)) {
                    directories.add(manifest.projectDir().resolve(option.substring(DIRECTORY_OPTION.length())).normalize());
                }
            }
        }
        // of every root, not only those of the file that changed: a client may name a file of another root
        roots.forEach(root -> directories.add(root.resolve(DEFAULT_DIRECTORY).normalize()));
        return directories;
    }

    /**
     * @return Whether the annotation processor reads the file for a client: a file of the directory of the client files,
     * or one outside it, or of another extension, that a client names
     */
    private static boolean isClientFile(Path file, Set<Path> directories, Collection<BeanDefinition<Object>> clients) {
        for (Path directory : directories) {
            if (file.startsWith(directory) && (hasExtension(file, DOCUMENT_EXTENSIONS) || hasExtension(file, SCHEMA_EXTENSIONS))) {
                return true;
            }
            for (BeanDefinition<Object> client : clients) {
                if (isSchema(file, directory, client) || client.getExecutableMethods().stream()
                        .anyMatch(method -> isDocument(file, directory, documentName(method)))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSchema(Path file, Path directory, BeanDefinition<Object> client) {
        String name = client.stringValue(GraphQLClient.class, "schema").orElse("").strip();
        if (name.isEmpty()) {
            return false;
        }
        Path schema = directory.resolve(name).normalize();
        // the schema of a client is a file, or the schema files of a directory
        return file.equals(schema) || file.startsWith(schema) && hasExtension(file, SCHEMA_EXTENSIONS);
    }

    private static boolean hasExtension(Path file, List<String> extensions) {
        String name = file.getFileName().toString();
        return extensions.stream().anyMatch(name::endsWith);
    }

    /**
     * Compiles every source once the runtime applied the change it is applying now, even when that restarted the
     * application: a source saved together with a file is compiled alone, unless it is a client that the file is
     * compiled into. It waits for the runtime on a thread of its own: a watch runs on the thread that applies the changes.
     *
     * @param files The files changed
     */
    private void compile(List<Path> files) {
        synchronized (changed) {
            changed.addAll(files);
            if (requested) {
                return;
            }
            requested = true;
        }
        runtime.whenReady().thenRunAsync(this::compileChanged, task -> Thread.ofVirtual().name("graphql-client-compiler").start(task))
            .exceptionally(e -> {
                LOG.warn("Could not compile the changed GraphQL client files: {}", e.getMessage(), e);
                return null;
            });
    }

    private void compileChanged() {
        int compilation;
        synchronized (changed) {
            // a file changed from now on asks for another compilation
            requested = false;
            compilation = ++compilations;
        }
        runtime.reload();
        if (!awaitCompiled(compilation)) {
            return;
        }
        List<Path> files;
        synchronized (changed) {
            if (requested || compilation != compilations) {
                // checked once the later compilation has run
                return;
            }
            files = List.copyOf(changed);
            changed.clear();
        }
        runtime.context().filter(BeanContext::isRunning).ifPresent(context -> warnIfStale(files, directories(), clients(context)));
    }

    /**
     * Waits while a compilation that failed was not recovered from. A source that is fixed is compiled without this bean,
     * which the runtime does not tell of it: it may not even change a class.
     *
     * @param compilation The number of the compilation
     * @return Whether the sources compiled, rather than that a later compilation replaced this one or the runtime closed
     */
    private boolean awaitCompiled(int compilation) {
        while (runtime.lastFailure().isPresent()) {
            synchronized (changed) {
                if (compilation != compilations) {
                    return false;
                }
            }
            if (!runtime.isReloading() && runtime.context().filter(BeanContext::isRunning).isEmpty()) {
                return false;
            }
            try {
                Thread.sleep(RECOVERY_INTERVAL);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        // the failure is cleared before the application restarts
        runtime.whenReady().join();
        return true;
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
                String compiled = method.stringValue(PreparedOperation.class, "sha256").orElse("");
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
        return !name.isEmpty() && documents(directory, name).anyMatch(file::equals);
    }

    private static boolean isHidden(Path file, Path directory, String name) {
        return documents(directory, name).takeWhile(document -> !document.equals(file)).anyMatch(Files::isRegularFile);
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
        } catch (IOException e) {
            // deleted since it was found
            return "";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
