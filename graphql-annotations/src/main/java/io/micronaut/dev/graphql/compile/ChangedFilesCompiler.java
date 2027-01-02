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
package io.micronaut.dev.graphql.compile;

import io.micronaut.context.BeanContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.dev.DevRuntime;
import io.micronaut.dev.compile.SourceKind;
import io.micronaut.dev.manifest.DevManifest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Has the development runtime compile the application again for changed files that the annotation processor compiles into
 * its classes. The runtime compiles sources only, so nothing else would: the files are resources to it.
 *
 * <p>It is no bean, as the development runtime may not be on the classpath: a bean that requires the runtime creates it.</p>
 *
 * @author graemerocher
 * @since 6.0.0
 */
@Internal
public final class ChangedFilesCompiler {

    private static final Logger LOG = LoggerFactory.getLogger(ChangedFilesCompiler.class);

    /**
     * How often to look whether a compilation that failed was recovered from.
     */
    private static final Duration RECOVERY_INTERVAL = Duration.ofMillis(200);

    private final DevRuntime runtime;
    private final String description;
    private final BiConsumer<BeanContext, List<Path>> compiled;
    /**
     * The files changed that were not handed on since: those of every change that shares a compilation, and those of the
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
     * @param runtime The development runtime
     * @param description What the files are, for the log
     * @param compiled Given the context that runs once the sources compiled, and every file changed since the last time
     *                 once each is as it was compiled
     */
    public ChangedFilesCompiler(DevRuntime runtime, String description, BiConsumer<BeanContext, List<Path>> compiled) {
        this.runtime = runtime;
        this.description = description;
        this.compiled = compiled;
    }

    /**
     * Compiles every source once the runtime applied the change it is applying now, even when that restarted the
     * application: a source saved together with a file is compiled alone, unless it is one that the file is compiled
     * with. The runtime restarts the application when a class changed, and reports a compilation that failed, such as for
     * a file that is not valid. It waits for the runtime on a thread of its own: a watch runs on the thread that applies
     * the changes.
     *
     * @param files The files changed
     */
    public void compile(List<Path> files) {
        synchronized (changed) {
            changed.addAll(files);
            if (requested) {
                return;
            }
            requested = true;
        }
        runtime.whenReady().thenRunAsync(this::compileChanged, task -> Thread.ofVirtual().name("graphql-compiler").start(task))
            .exceptionally(e -> {
                synchronized (changed) {
                    requested = false;
                }
                LOG.warn("Could not compile the changed {}: {}", description, e.getMessage(), e);
                return null;
            });
    }

    /**
     * @param option A processor option that names a directory, absolute or relative to the project directory
     * @return The directories that the option names for the sources of the application, of which each language has its own
     */
    public Set<Path> directories(String option) {
        return Stream.of(SourceKind.values()).flatMap(kind -> directories(kind, option)).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * @param option A processor option that names a directory, absolute or relative to the project directory
     * @param unless Another processor option, with which the processor may not read the directory
     * @param value The value of the other option with which it does not, which the processor reads without the spaces around it
     * @return The directories that the option names for the sources of the application, except those of a language whose
     * other option has the value
     */
    public Set<Path> directories(String option, String unless, String value) {
        return Stream.of(SourceKind.values())
            .filter(kind -> values(kind, unless).map(String::trim).noneMatch(value::equals))
            .flatMap(kind -> directories(kind, option))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Stream<Path> directories(SourceKind kind, String option) {
        return values(kind, option).map(directory -> runtime.manifest().projectDir().resolve(directory).normalize());
    }

    private Stream<String> values(SourceKind kind, String option) {
        String argument = "-A" + option + "=";
        DevManifest manifest = runtime.manifest();
        Stream<String> arguments = manifest.compileOptions(kind).stream()
            .filter(compileOption -> compileOption.startsWith(argument))
            .map(compileOption -> compileOption.substring(argument.length()));
        // groovyc has no processor options: the processor reads a system property of the JVM that compiles, which is this
        // one. The other compilers ignore the property
        boolean groovy = kind == SourceKind.GROOVY && !manifest.sourceRoots(kind).isEmpty();
        return Stream.concat(arguments, groovy ? Stream.ofNullable(System.getProperty(option)) : Stream.empty());
    }

    private void compileChanged() {
        try {
            boolean savedAgain;
            do {
                savedAgain = compileOnce();
            } while (savedAgain);
        } catch (RuntimeException | Error e) {
            LOG.warn("Could not compile the changed {}: {}", description, e.getMessage(), e);
        }
    }

    /**
     * Compiles the files changed so far, and hands them on once each is as it was compiled, unless a later compilation
     * does.
     *
     * @return Whether a file was saved again since it was read, so that they are to be compiled once more. If the
     * application restarted, the runtime tells the new context of that change, so nothing else has these files handed on
     */
    private boolean compileOnce() {
        int compilation;
        List<Path> compiling;
        synchronized (changed) {
            // a file changed from now on asks for another compilation
            requested = false;
            compilation = ++compilations;
            compiling = List.copyOf(changed);
        }
        // Read and hash outside the monitor so file I/O never blocks incoming watch events.
        Map<Path, Optional<String>> digests = HashMap.newHashMap(compiling.size());
        for (Path file : compiling) {
            digests.put(file, digest(file));
        }
        runtime.reload();
        if (!awaitCompiled(compilation)) {
            return false;
        }
        List<Path> files;
        synchronized (changed) {
            if (isReplaced(compilation)) {
                return false;
            }
            files = List.copyOf(changed);
        }
        if (files.stream().anyMatch(file -> !digest(file).equals(digests.getOrDefault(file, Optional.empty())))) {
            return true;
        }
        synchronized (changed) {
            if (isReplaced(compilation)) {
                return false;
            }
            changed.clear();
        }
        runtime.context().filter(BeanContext::isRunning).ifPresent(context -> compiled.accept(context, files));
        LOG.debug("The application was compiled for the changed {} {}", description, files);
        return false;
    }

    /**
     * @param compilation The number of a compilation
     * @return Whether a later one started or is asked for, which hands the files on once it has run
     */
    private boolean isReplaced(int compilation) {
        synchronized (changed) {
            return requested || compilation != compilations;
        }
    }

    /**
     * @return The SHA-256 digest of a file, or empty if it does not exist or cannot be read
     */
    private static Optional<String> digest(Path file) {
        try {
            return Optional.of(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file))));
        } catch (IOException _) {
            return Optional.empty();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /**
     * Waits while a compilation that failed was not recovered from. A source that is fixed is compiled without this class,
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
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        // the failure is cleared before the application restarts
        runtime.whenReady().join();
        return true;
    }
}
