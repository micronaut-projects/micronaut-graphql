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
/**
 * The work actions of the {@code io.micronaut.graphql} Gradle plugin. They run in a worker whose class loader
 * holds the {@code graphqlGenerator} configuration, so that the generator and GraphQL Java stay off the build
 * class path.
 *
 * @since 6.0.0
 */
@NullMarked
package io.micronaut.graphql.gradle.worker;

import org.jspecify.annotations.NullMarked;
