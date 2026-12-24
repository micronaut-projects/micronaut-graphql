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
package io.micronaut.graphql;

import io.micronaut.core.annotation.Internal;

import java.util.concurrent.CompletableFuture;

/**
 * The result of a resolver method that runs on an executor. It belongs to the field alone, so a
 * field that times out may cancel it, which interrupts the method. Another pending value, such as
 * that of a data loader, may be shared, and is left alone.
 *
 * @param <T> the type of the value
 */
@Internal
public final class OffloadedFetch<T> extends CompletableFuture<T> {
}
