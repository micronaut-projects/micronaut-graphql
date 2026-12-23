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
 * Development mode support for the GraphQL client. It is outside {@code io.micronaut.graphql}, whose requirements apply
 * to its subpackages too when the server module is on the classpath, so that it exists in an application that only calls
 * a GraphQL service.
 *
 * @author graemerocher
 * @since 6.0.0
 */
@NullMarked
package io.micronaut.dev.graphql.client;

import org.jspecify.annotations.NullMarked;
