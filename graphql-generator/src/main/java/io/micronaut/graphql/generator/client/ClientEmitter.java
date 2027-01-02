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
package io.micronaut.graphql.generator.client;

import java.util.Map;

/**
 * Service provider interface for emitting GraphQL client source files from a lowered {@link ClientModel}.
 *
 * <p>Implementations are discovered via {@link java.util.ServiceLoader} and selected using
 * {@link ClientGeneratorConfig#style()}. The built-in emitter uses Micronaut SourceGen and registers
 * under the name {@value ClientGeneratorConfig#DEFAULT_STYLE}.</p>
 *
 * @since 6.0.0
 */
public interface ClientEmitter {

    /**
     * Returns the unique style name identifying this emitter.
     *
     * @return the unique style name identifying this emitter (for example {@code "records"})
     */
    String name();

    /**
     * Emits source files for the given lowered client model.
     *
     * @param model the lowered client model
     * @return a map of the names of the files of the package directory (such as {@code "GetBookQuery.java"},
     *         {@code "GetBookQuery.kt"} or {@code "package-info.java"}, without a directory) to source file contents,
     *         without {@link ClientGenerator#GENERATED_MARKER}
     */
    Map<String, String> emit(ClientModel model);
}
