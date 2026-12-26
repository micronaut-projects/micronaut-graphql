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
package io.micronaut.graphql.benchmarks.schemafirst;

import io.micronaut.graphql.GraphQLRequest;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counts the backend calls of one request. It travels in the request's extensions, which both a
 * resolver method and a {@code @Batched} method can read from their {@link GraphQLRequest}
 * parameter, so that requests that run at the same time on other threads each count their own.
 */
public final class BackendCalls {

    /**
     * The extension of the request that holds its counter.
     */
    public static final String EXTENSION = "benchmark.backendCalls";

    private final AtomicInteger count = new AtomicInteger();

    /**
     * @return the extensions of a request that counts its backend calls with this counter
     */
    public Map<String, Object> extensions() {
        return Map.of(EXTENSION, this);
    }

    /**
     * @return the number of backend calls counted
     */
    public int count() {
        return count.get();
    }

    void increment() {
        count.incrementAndGet();
    }

    /**
     * @param request a request
     * @return its counter, or {@code null} if it doesn't count its backend calls
     */
    static @Nullable BackendCalls of(@Nullable GraphQLRequest request) {
        return request != null && request.getExtensions().get(EXTENSION) instanceof BackendCalls calls ? calls : null;
    }
}
