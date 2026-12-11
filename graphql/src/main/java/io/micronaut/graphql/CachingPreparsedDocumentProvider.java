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

import graphql.ExecutionInput;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.execution.preparsed.PreparsedDocumentProvider;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Caches parsed and validated documents, so that a document sent again is neither parsed nor
 * validated again. The cache is bounded, evicting the least recently used documents. A document
 * that fails to parse or validate is not cached, so that invalid documents cannot evict valid ones.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
final class CachingPreparsedDocumentProvider implements PreparsedDocumentProvider {

    private final Map<String, PreparsedDocumentEntry> cache;

    CachingPreparsedDocumentProvider(int maximumSize) {
        this.cache = new ConcurrentLinkedHashMap.Builder<String, PreparsedDocumentEntry>()
                .maximumWeightedCapacity(maximumSize)
                .build();
    }

    @Override
    public CompletableFuture<PreparsedDocumentEntry> getDocumentAsync(ExecutionInput executionInput,
                                                                      Function<ExecutionInput, PreparsedDocumentEntry> parseAndValidateFunction) {
        String document = executionInput.getQuery();
        PreparsedDocumentEntry entry = cache.get(document);
        if (entry == null) {
            entry = parseAndValidateFunction.apply(executionInput);
            if (!entry.hasErrors()) {
                cache.put(document, entry);
            }
        }
        return CompletableFuture.completedFuture(entry);
    }

    /**
     * @return the number of cached documents
     */
    int size() {
        return cache.size();
    }
}
