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
import graphql.GraphQLContext;
import graphql.ParseAndValidate;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.execution.preparsed.PreparsedDocumentProvider;
import graphql.parser.ParserOptions;
import graphql.validation.QueryComplexityLimits;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap;
import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Caches parsed and validated documents, so that a document sent again is neither parsed nor
 * validated again. The cache is bounded, evicting the least recently used documents. A document
 * that fails to parse or validate is not cached, so that invalid documents cannot evict valid ones.
 *
 * <p>A document is parsed and validated under the settings of the request that sent it: its
 * {@link ParserOptions} and {@link QueryComplexityLimits}, which are part of the cache key, so a
 * document validated under laxer settings is not reused for a request with stricter ones. A request
 * that selects its own validation rules is not cached at all.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
final class CachingPreparsedDocumentProvider implements PreparsedDocumentProvider {

    private final Map<Key, PreparsedDocumentEntry> cache;

    CachingPreparsedDocumentProvider(int maximumSize) {
        this.cache = new ConcurrentLinkedHashMap.Builder<Key, PreparsedDocumentEntry>()
                .maximumWeightedCapacity(maximumSize)
                .build();
    }

    @Override
    public CompletableFuture<PreparsedDocumentEntry> getDocumentAsync(ExecutionInput executionInput,
                                                                      Function<ExecutionInput, PreparsedDocumentEntry> parseAndValidateFunction) {
        GraphQLContext context = executionInput.getGraphQLContext();
        if (context.hasKey(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT)) {
            // rules chosen for this request cannot be compared with those of a cached entry
            return CompletableFuture.completedFuture(parseAndValidateFunction.apply(executionInput));
        }
        Key key = new Key(executionInput.getQuery(), context.get(ParserOptions.class), context.get(QueryComplexityLimits.KEY));
        PreparsedDocumentEntry entry = cache.get(key);
        if (entry == null) {
            entry = parseAndValidateFunction.apply(executionInput);
            if (!entry.hasErrors()) {
                cache.put(key, entry);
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

    /**
     * A document and the settings it was parsed and validated under. The settings are compared by
     * identity, since they do not implement {@code equals}: the executor uses one instance of each.
     *
     * @param document the document
     * @param parserOptions the parser options of the request, if any
     * @param limits the validation limits of the request, if any
     */
    private record Key(String document, @Nullable Object parserOptions, @Nullable Object limits) {

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other
                    && document.equals(other.document)
                    && parserOptions == other.parserOptions
                    && limits == other.limits;
        }

        @Override
        public int hashCode() {
            return document.hashCode() * 31 + System.identityHashCode(parserOptions) * 17 + System.identityHashCode(limits);
        }
    }
}
