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
package io.micronaut.graphql.gradle.worker;

import org.gradle.workers.WorkAction;

/**
 * Generates the client sources. It only delegates to {@link GeneratorRunner}, so that its own class does not refer to the
 * generator, which only the worker class loader holds.
 *
 * @since 6.0.0
 */
public abstract class GenerateClientAction implements WorkAction<GraphQLWorkParameters> {

    @Override
    public void execute() {
        GeneratorRunner.generateClient(getParameters());
    }
}
