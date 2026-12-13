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
import java.util.Objects;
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
 * that selects its own validation rules or exceeds the maximum document length is not cached at
 * all.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
final class CachingPreparsedDocumentProvider implements PreparsedDocumentProvider {

    private final Map<Key, PreparsedDocumentEntry> cache;
    private final int maximumDocumentLength;

    CachingPreparsedDocumentProvider(int maximumSize) {
        this(maximumSize, GraphQLExecutionConfiguration.DocumentCacheConfiguration.DEFAULT_MAXIMUM_DOCUMENT_LENGTH);
    }

    CachingPreparsedDocumentProvider(int maximumSize, int maximumDocumentLength) {
        this.cache = new ConcurrentLinkedHashMap.Builder<Key, PreparsedDocumentEntry>()
                .maximumWeightedCapacity(maximumSize)
                .build();
        this.maximumDocumentLength = maximumDocumentLength;
    }

    @Override
    public CompletableFuture<PreparsedDocumentEntry> getDocumentAsync(ExecutionInput executionInput,
                                                                      Function<ExecutionInput, PreparsedDocumentEntry> parseAndValidateFunction) {
        GraphQLContext context = executionInput.getGraphQLContext();
        String query = executionInput.getQuery();
        if (query.length() > maximumDocumentLength || context.hasKey(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT)) {
            // rules chosen for this request cannot be compared with those of a cached entry, and
            // overly large documents are not held in memory
            return CompletableFuture.completedFuture(parseAndValidateFunction.apply(executionInput));
        }
        Key key = new Key(query, context.get(ParserOptions.class), context.get(QueryComplexityLimits.KEY));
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

    private static boolean settingsEqual(@Nullable Object a, @Nullable Object b) {
        if (a == b) {
            return true;
        }
        if (a instanceof ParserOptions pa && b instanceof ParserOptions pb) {
            return pa.getMaxTokens() == pb.getMaxTokens()
                    && pa.getMaxCharacters() == pb.getMaxCharacters()
                    && pa.getMaxWhitespaceTokens() == pb.getMaxWhitespaceTokens()
                    && pa.getMaxNumericLiteralCharacters() == pb.getMaxNumericLiteralCharacters()
                    && pa.getMaxRuleDepth() == pb.getMaxRuleDepth()
                    && pa.isCaptureIgnoredChars() == pb.isCaptureIgnoredChars()
                    && pa.isCaptureSourceLocation() == pb.isCaptureSourceLocation()
                    && pa.isCaptureLineComments() == pb.isCaptureLineComments()
                    && pa.isReaderTrackData() == pb.isReaderTrackData()
                    && pa.isRedactTokenParserErrorMessages() == pb.isRedactTokenParserErrorMessages()
                    && Objects.equals(pa.getParsingListener(), pb.getParsingListener());
        }
        if (a instanceof QueryComplexityLimits la && b instanceof QueryComplexityLimits lb) {
            return la.getMaxDepth() == lb.getMaxDepth()
                    && la.getMaxFieldsCount() == lb.getMaxFieldsCount();
        }
        return Objects.equals(a, b);
    }

    private static int settingsHash(@Nullable Object value) {
        if (value instanceof ParserOptions p) {
            return Objects.hash(p.getMaxTokens(), p.getMaxCharacters(), p.getMaxWhitespaceTokens(),
                    p.getMaxNumericLiteralCharacters(), p.getMaxRuleDepth(),
                    p.isCaptureIgnoredChars(), p.isCaptureSourceLocation(), p.isCaptureLineComments(),
                    p.isReaderTrackData(), p.isRedactTokenParserErrorMessages(), p.getParsingListener());
        }
        if (value instanceof QueryComplexityLimits l) {
            return Objects.hash(l.getMaxDepth(), l.getMaxFieldsCount());
        }
        return Objects.hashCode(value);
    }

    /**
     * A document and the settings it was parsed and validated under.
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
                    && settingsEqual(parserOptions, other.parserOptions)
                    && settingsEqual(limits, other.limits);
        }

        @Override
        public int hashCode() {
            return (document.hashCode() * 31 + settingsHash(parserOptions)) * 17 + settingsHash(limits);
        }
    }
}
