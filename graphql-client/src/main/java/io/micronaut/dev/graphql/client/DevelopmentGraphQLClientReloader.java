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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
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
     * The extensions of the schemas and documents of a client.
     */
    private static final String[] CLIENT_FILES = {"**/*.graphql", "**/*.gql", "**/*.graphqls", "**/*.gqls"};

    /**
     * The extensions of a document, in the order in which the annotation processor looks for its file.
     */
    private static final List<String> DOCUMENT_EXTENSIONS = List.of(".graphql", ".gql");

    /**
     * The directory of the GraphQL client files in a resource root, which the annotation processor reads by default.
     */
    private static final String DEFAULT_DIRECTORY = "graphql-client";

    /**
     * The compiler option that names another directory, absolute or relative to the project directory.
     */
    private static final String DIRECTORY_OPTION = "-Amicronaut.graphql.client.dir=";

    private final BeanContext beanContext;
    private final DevRuntime runtime;
    /**
     * Whether a compilation is asked for that has not started, which takes every file changed until it does.
     */
    private final AtomicBoolean requested = new AtomicBoolean();

    /**
     * @param beanContext The context, watched when it can be
     * @param runtime The development runtime
     */
    DevelopmentGraphQLClientReloader(BeanContext beanContext, DevRuntime runtime) {
        this.beanContext = beanContext;
        this.runtime = runtime;
        if (beanContext instanceof WatchableBeanContext watchable) {
            for (ResourceKind kind : List.of(ResourceKind.CONFIG, ResourceKind.OTHER)) {
                watchable.resources(kind).include(CLIENT_FILES).watch(this::onChange);
            }
        }
    }

    private void onChange(ResourceChange change) {
        if (change.initial() || change.isEmpty()) {
            return;
        }
        Collection<BeanDefinition<Object>> clients = clients(beanContext);
        if (clients.isEmpty()) {
            return;
        }
        Set<Path> directories = directories(change.roots());
        List<Path> files = Stream.concat(change.changed().stream(), change.removed().stream())
            .filter(file -> isClientFile(file, directories, clients))
            .toList();
        if (!files.isEmpty()) {
            LOG.info("Compiling the application again for the GraphQL client files {}, which are compiled into its clients", files);
            compile(context -> warnIfStale(files, directories, clients(context)));
        }
    }

    private static Collection<BeanDefinition<Object>> clients(BeanContext context) {
        return context.getBeanDefinitions(Qualifiers.byStereotype(GraphQLClient.class));
    }

    /**
     * @param roots The resource roots that a change is in
     * @return The directories that the annotation processor may have read the files of the clients from
     */
    private Set<Path> directories(List<Path> roots) {
        Set<Path> directories = new LinkedHashSet<>();
        DevManifest manifest = runtime.manifest();
        for (SourceKind kind : SourceKind.values()) {
            for (String option : manifest.compileOptions(kind)) {
                if (option.startsWith(DIRECTORY_OPTION)) {
                    directories.add(manifest.projectDir().resolve(option.substring(DIRECTORY_OPTION.length())).normalize());
                }
            }
        }
        roots.forEach(root -> directories.add(root.resolve(DEFAULT_DIRECTORY)));
        return directories;
    }

    private static boolean isClientFile(Path file, Set<Path> directories, Collection<BeanDefinition<Object>> clients) {
        for (Path directory : directories) {
            if (file.startsWith(directory)) {
                return true;
            }
            for (BeanDefinition<Object> client : clients) {
                // a client may name a schema outside the directory, such as that of the server in the same application
                String schema = client.stringValue(GraphQLClient.class, "schema").orElse("").strip();
                if (!schema.isEmpty() && file.startsWith(directory.resolve(schema).normalize())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Compiles every source once the runtime applied the change it is applying now, even when that restarted the
     * application: a source saved together with the file is compiled alone, unless it is a client that the file is
     * compiled into. It waits for the runtime on a thread of its own: a watch runs on the thread that applies the changes.
     *
     * @param compiled Given the context that runs once the sources compiled
     */
    private void compile(Consumer<BeanContext> compiled) {
        if (!requested.compareAndSet(false, true)) {
            return;
        }
        runtime.whenReady().thenRunAsync(() -> {
            requested.set(false);
            runtime.reload();
            if (runtime.lastFailure().isEmpty()) {
                runtime.context().filter(BeanContext::isRunning).ifPresent(compiled);
            }
        }, task -> Thread.ofVirtual().name("graphql-client-compiler").start(task)).exceptionally(e -> {
            LOG.warn("Could not compile the changed GraphQL client files: {}", e.getMessage(), e);
            return null;
        });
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
     * @return Whether the file is a document that an operation was compiled with, whose content changed since
     */
    private static boolean isStale(Path file, Set<Path> directories, Collection<BeanDefinition<Object>> clients) {
        for (BeanDefinition<Object> client : clients) {
            for (ExecutableMethod<Object, ?> method : client.getExecutableMethods()) {
                String name = method.stringValue(GraphQLOperation.class, "documentName").orElse("").strip();
                String compiled = method.stringValue(PreparedOperation.class, "sha256").orElse("");
                if (!name.isEmpty() && !compiled.isEmpty()
                        && directories.stream().anyMatch(directory -> isDocument(file, directory, name)) && !compiled.equals(sha256(file))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isDocument(Path file, Path directory, String name) {
        return DOCUMENT_EXTENSIONS.stream().anyMatch(extension -> file.equals(directory.resolve(name + extension).normalize()));
    }

    private static String sha256(Path file) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (IOException e) {
            // deleted: not the document that was compiled
            return "";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
