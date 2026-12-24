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
import io.micronaut.dev.graphql.compile.ChangedFilesCompiler;
import jakarta.inject.Singleton;

import java.nio.file.Path;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Has the development runtime compile the application again for a changed SDL file that the annotation processor
 * compiles into its classes. It exists only when the development runtime runs the application.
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

    private final DevRuntime runtime;

    /**
     * @param runtime The development runtime
     */
    SchemaCompiler(DevRuntime runtime) {
        this.runtime = runtime;
    }

    /**
     * @param compiled Given the context that runs once the sources compiled, and every file changed since the last time
     * @return Compiles the application again for the SDL files changed
     */
    ChangedFilesCompiler forFiles(BiConsumer<BeanContext, List<Path>> compiled) {
        return new ChangedFilesCompiler(runtime, "GraphQL schema files", compiled);
    }
}
