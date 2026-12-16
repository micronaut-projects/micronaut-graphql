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
import graphql.ExecutionResult;
import graphql.GraphQLContext;
import graphql.ParseAndValidate;
import graphql.execution.instrumentation.Instrumentation;
import graphql.execution.instrumentation.InstrumentationContext;
import graphql.execution.instrumentation.InstrumentationState;
import graphql.execution.instrumentation.SimplePerformantInstrumentation;
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters;
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters;
import graphql.execution.preparsed.PreparsedDocumentEntry;
import graphql.execution.preparsed.PreparsedDocumentProvider;
import graphql.parser.ParserOptions;
import graphql.schema.GraphQLSchema;
import graphql.validation.QueryComplexityLimits;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap;
import org.jspecify.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Caches parsed and validated documents, so that a document sent again is neither parsed nor
 * validated again. The cache is bounded by the number of documents and by their total length in
 * characters, evicting the least recently used documents. A document that fails to parse or
 * validate is not cached, so that invalid documents cannot evict valid ones.
 *
 * <p>When the depth or complexity of documents is limited, which GraphQL Java checks only once it
 * has taken the document from this cache, a document is cached only once a request executes it,
 * which the {@link #admission() admission} instrumentation, chained after the limits, records: a
 * document that the limits reject is not cached either.</p>
 *
 * <p>A document is parsed and validated under the settings of the request that sent it: its
 * {@link ParserOptions} and {@link QueryComplexityLimits}, which are part of the cache key, so a
 * document validated under laxer settings is not reused for a request with stricter ones. A request
 * that selects its own validation rules or exceeds the maximum document length is not cached at
 * all.</p>
 *
 * <p>GraphQL Java validates a document against the schema that the request executes against,
 * which an {@link Instrumentation#instrumentSchema instrumentation} may select for each request.
 * The {@link #schemas() schemas} instrumentation, chained after the others, records that schema,
 * which is part of the cache key, compared by identity and held weakly so that the cache does not
 * keep a schema alive. A {@link graphql.GraphQL} derived from the bean for another schema thus does
 * not share its documents, and a request whose schema is not recorded, such as one of a
 * {@link graphql.GraphQL} that kept this provider without the instrumentation, is not cached.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
final class CachingPreparsedDocumentProvider implements PreparsedDocumentProvider {

    /**
     * The {@link GraphQLContext} key of the schema that a request executes against, with the
     * execution it was recorded for.
     */
    static final String SCHEMA_KEY = CachingPreparsedDocumentProvider.class.getName() + ".schema";

    /**
     * Records the schema that a request executes against, in its {@link GraphQLContext} and for an
     * interceptor that asked for it with {@link ExecutionSchema}. It is chained after the other
     * instrumentations of a {@link graphql.GraphQL} bean, whether its documents are cached or not.
     */
    static final Instrumentation SCHEMA_RECORDING = new SchemaRecording();

    /**
     * The {@link GraphQLContext} key of a document that is cached once a request executes it.
     */
    private static final String PENDING_KEY = CachingPreparsedDocumentProvider.class.getName() + ".pending";

    /**
     * Held under {@link #SCHEMA_KEY} in place of a schema once executions that share a context
     * have overlapped: none of them can tell which schema was recorded for it, so each parses and
     * validates its document itself.
     */
    private static final Object OVERLAPPING = new Object();

    private final ConcurrentLinkedHashMap<Key, PreparsedDocumentEntry> cache;
    private final int maximumSize;
    private final int maximumDocumentLength;
    private final boolean admitOnExecution;
    private final Instrumentation admission = new Admission();
    private final Instrumentation schemas = SCHEMA_RECORDING;

    /**
     * @param maximumSize           the maximum number of cached documents
     * @param maximumWeight         the maximum total length, in characters, of the cached documents
     * @param maximumDocumentLength the maximum length, in characters, of a document that is cached
     * @param admitOnExecution      whether a document is cached only once a request executes it,
     *                              see {@link #admission()}
     */
    CachingPreparsedDocumentProvider(int maximumSize, long maximumWeight, int maximumDocumentLength, boolean admitOnExecution) {
        // the map bounds the total length of the documents, and admit(...) their number
        this.cache = new ConcurrentLinkedHashMap.Builder<Key, PreparsedDocumentEntry>()
                .maximumWeightedCapacity(maximumWeight)
                .weigher((Key key, PreparsedDocumentEntry entry) -> Math.max(key.document().length(), 1))
                .build();
        this.maximumSize = maximumSize;
        // a document heavier than the whole cache would evict every other one, and then itself
        this.maximumDocumentLength = (int) Math.min(maximumDocumentLength, maximumWeight);
        this.admitOnExecution = admitOnExecution;
    }

    /**
     * The instrumentation that caches the document of a request once the request executes it, for a
     * cache that {@code admitOnExecution}. Chained after the instrumentations that limit the depth
     * and complexity of documents, it is not reached for a document that they reject.
     *
     * @return the instrumentation
     */
    Instrumentation admission() {
        return admission;
    }

    /**
     * The instrumentation that records the schema that a request executes against, when another
     * instrumentation selects one. It must be chained after every instrumentation that may select
     * the schema.
     *
     * @return the instrumentation
     */
    Instrumentation schemas() {
        return schemas;
    }

    @Override
    public CompletableFuture<PreparsedDocumentEntry> getDocumentAsync(ExecutionInput executionInput,
                                                                      Function<ExecutionInput, PreparsedDocumentEntry> parseAndValidateFunction) {
        GraphQLContext context = executionInput.getGraphQLContext();
        String query = executionInput.getQuery();
        GraphQLSchema schema = recordedSchema(executionInput);
        if (schema == null || query.length() > maximumDocumentLength
                || context.hasKey(ParseAndValidate.INTERNAL_VALIDATION_PREDICATE_HINT)) {
            // a document validated against an unknown schema, or under rules chosen for this request,
            // cannot be compared with a cached entry, and overly large documents are not held in memory
            return CompletableFuture.completedFuture(parseAndValidateFunction.apply(executionInput));
        }
        Key key = new Key(query, context.get(ParserOptions.class), context.get(QueryComplexityLimits.KEY),
                new SchemaReference(schema));
        PreparsedDocumentEntry entry = cache.get(key);
        if (entry == null) {
            entry = parseAndValidateFunction.apply(executionInput);
            if (!entry.hasErrors()) {
                if (admitOnExecution) {
                    context.put(PENDING_KEY, new Pending(key, entry));
                } else {
                    admit(key, entry);
                }
            }
        }
        return CompletableFuture.completedFuture(entry);
    }

    /**
     * Caches a document, then evicts the least recently used documents beyond the maximum number,
     * the map itself evicting those beyond the maximum total length. Documents are cached only
     * once they are parsed and validated, so serializing their admission costs little.
     *
     * @param key the key of the document
     * @param entry the parsed and validated document
     */
    private synchronized void admit(Key key, PreparsedDocumentEntry entry) {
        cache.put(key, entry);
        while (cache.size() > maximumSize) {
            Iterator<Key> eldest = cache.ascendingKeySetWithLimit(1).iterator();
            if (!eldest.hasNext()) {
                break;
            }
            cache.remove(eldest.next());
        }
    }

    /**
     * @return the number of cached documents
     */
    int size() {
        return cache.size();
    }

    /**
     * @return the total weight of the cached documents
     */
    long weightedSize() {
        return cache.weightedSize();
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
     * @return the schema recorded for this execution of the input, which is taken from its
     * context, or {@code null} if none was: a context that is used again, for another execution,
     * may still have the schema recorded for an earlier one, by a {@link graphql.GraphQL} with
     * another schema, and executions that share a context and overlap leave none
     */
    private static @Nullable GraphQLSchema recordedSchema(ExecutionInput executionInput) {
        RecordedSchema[] taken = new RecordedSchema[1];
        // taken atomically, so that an execution recording its schema meanwhile finds it either
        // still there, and marks the context as overlapping, or gone
        executionInput.getGraphQLContext().compute(SCHEMA_KEY, (key, recorded) -> {
            if (recorded instanceof RecordedSchema schema) {
                taken[0] = schema;
                return null;
            }
            return recorded;
        });
        RecordedSchema recorded = taken[0];
        // the input itself, rather than its execution id, which an application may give several
        // executions that share a context
        return recorded != null && recorded.input() == executionInput ? recorded.schema() : null;
    }

    /**
     * A document and the settings it was parsed and validated under.
     *
     * @param document the document
     * @param parserOptions the parser options of the request, if any
     * @param limits the validation limits of the request, if any
     * @param schema the schema it was validated against
     */
    private record Key(String document, @Nullable Object parserOptions, @Nullable Object limits,
                       SchemaReference schema) {

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other
                    && document.equals(other.document)
                    && settingsEqual(parserOptions, other.parserOptions)
                    && settingsEqual(limits, other.limits)
                    && schema.equals(other.schema);
        }

        @Override
        public int hashCode() {
            return ((document.hashCode() * 31 + settingsHash(parserOptions)) * 17 + settingsHash(limits)) * 13
                    + schema.hashCode();
        }
    }

    /**
     * A schema, compared by identity and held weakly: once the schema is collected, the key of a
     * document validated against it equals no other, and the document is eventually evicted.
     */
    private static final class SchemaReference {
        private final WeakReference<GraphQLSchema> schema;
        private final int hash;

        SchemaReference(GraphQLSchema schema) {
            this.schema = new WeakReference<>(schema);
            this.hash = System.identityHashCode(schema);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof SchemaReference other) || hash != other.hash) {
                return false;
            }
            GraphQLSchema referent = schema.get();
            return referent != null && referent == other.schema.get();
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    /**
     * The schema that an execution executes against.
     *
     * @param input  the input of the execution, which GraphQL Java gives both the instrumentation
     *               and the document provider
     * @param schema its schema
     */
    record RecordedSchema(ExecutionInput input, GraphQLSchema schema) {
    }

    /**
     * Records the schema that a request executes against: that of the {@link graphql.GraphQL} that
     * executes it, which may be derived from the bean for another schema, or the one another
     * instrumentation selected. It is recorded for the execution, which takes it before it
     * parses the document. An execution that finds the schema of another still recorded in a
     * context they share marks the context as overlapping instead, since either execution could
     * otherwise take the other's schema, and from then on no execution with that context is
     * served from the cache.
     */
    private static final class SchemaRecording extends SimplePerformantInstrumentation {

        @Override
        public GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters,
                                              @Nullable InstrumentationState state) {
            RecordedSchema recording = new RecordedSchema(parameters.getExecutionInput(), schema);
            parameters.getGraphQLContext().compute(SCHEMA_KEY, (key, recorded) -> recorded == null ? recording : OVERLAPPING);
            ExecutionSchema.record(parameters.getGraphQLContext(), schema);
            return schema;
        }
    }

    /**
     * A document parsed and validated for a request, which is cached once the request executes it.
     *
     * @param key the key of the document
     * @param entry the parsed and validated document
     */
    private record Pending(Key key, PreparsedDocumentEntry entry) {
    }

    /**
     * Caches the pending document of a request that is executed.
     */
    private final class Admission extends SimplePerformantInstrumentation {

        @Override
        public @Nullable InstrumentationContext<ExecutionResult> beginExecuteOperation(
                InstrumentationExecuteOperationParameters parameters,
                @Nullable InstrumentationState state) {
            GraphQLContext context = parameters.getExecutionContext().getGraphQLContext();
            Pending pending = context.get(PENDING_KEY);
            if (pending != null) {
                context.delete(PENDING_KEY);
                admit(pending.key(), pending.entry());
            }
            return super.beginExecuteOperation(parameters, state);
        }
    }
}
