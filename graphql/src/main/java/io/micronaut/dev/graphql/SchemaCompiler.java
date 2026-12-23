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
package io.micronaut.dev.graphql;

import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.env.DevelopmentActive;
import io.micronaut.core.annotation.Internal;
import io.micronaut.dev.DevRuntime;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Has the development runtime compile the application again for a changed SDL file that the annotation processor
 * compiles into its classes. The runtime compiles sources only, so nothing else would: an SDL file is a resource to it.
 *
 * @author graemerocher
 * @since 6.0.0
 */
@Internal
@Singleton
@DevelopmentActive
@Requires(classes = DevRuntime.class)
@Requires(beans = DevRuntime.class)
final class SchemaCompiler {

    private static final Logger LOG = LoggerFactory.getLogger(SchemaCompiler.class);

    private final DevRuntime runtime;
    /**
     * Whether a compilation is asked for that has not started, which takes every file changed until it does.
     */
    private final AtomicBoolean requested = new AtomicBoolean();

    /**
     * @param runtime The development runtime
     */
    SchemaCompiler(DevRuntime runtime) {
        this.runtime = runtime;
    }

    /**
     * Compiles every source once the runtime applied the change it is applying now, even when that restarted the
     * application: a source saved together with the SDL file is compiled alone, unless it is one that the SDL file is
     * compiled with. The runtime restarts the application when a class changed, and reports a compilation that failed,
     * such as for an SDL file that is not valid. It waits for the runtime on a thread of its own: a watch runs on the
     * thread that applies the changes.
     *
     * @param compiled Given the context that runs once the sources compiled
     */
    void compile(Consumer<BeanContext> compiled) {
        if (!requested.compareAndSet(false, true)) {
            return;
        }
        runtime.whenReady().thenRunAsync(() -> {
            requested.set(false);
            runtime.reload();
            if (runtime.lastFailure().isEmpty()) {
                runtime.context().filter(BeanContext::isRunning).ifPresent(compiled);
            }
        }, task -> Thread.ofVirtual().name("graphql-schema-compiler").start(task)).exceptionally(e -> {
            LOG.warn("Could not compile the changed GraphQL schema files: {}", e.getMessage(), e);
            return null;
        });
    }
}
