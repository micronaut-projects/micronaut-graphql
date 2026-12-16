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
import graphql.introspection.GoodFaithIntrospection;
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
     * Records the schema that a request executes against for an interceptor that asked for it
     * with {@link ExecutionSchema}. It is chained after the other instrumentations of a
     * {@link graphql.GraphQL} bean whose documents are not cached, in place of {@link #schemas()}.
     */
    static final Instrumentation SCHEMA_RECORDING = new ExecutionSchemaRecording();

    /**
     * The schema that the execution on this thread executes against, with its input, from the
     * instrumentation until the execution asks for its document. GraphQL Java instruments the
     * schema and then asks for the document on the same thread, one right after the other, so a
     * recording is only ever taken by its own execution, however an input or its context is
     * shared or used again. A recording is made for the copy of the input that the
     * instrumentation gives its execution, which no other execution has, so one that its
     * execution did not take, as when its {@link graphql.GraphQL} has another document provider,
     * is never taken by another, and the instrumentation removes it when the execution completes
     * on the thread.
     */
    private static final ThreadLocal<@Nullable Object> RECORDED = new ThreadLocal<>();

    /**
     * Held in {@link #RECORDED} in place of a schema when an input records a schema while one
     * that it recorded before was not taken, as when it executes again within its execution:
     * neither execution can tell which schema is its own, so it parses and validates its
     * document itself.
     */
    private static final Object OVERLAPPING = new Object();

    /**
     * The {@link GraphQLContext} key of a document that is cached once a request executes it.
     */
    private static final String PENDING_KEY = CachingPreparsedDocumentProvider.class.getName() + ".pending";

    private final ConcurrentLinkedHashMap<Key, PreparsedDocumentEntry> cache;
    private final int maximumSize;
    private final int maximumDocumentLength;
    private final boolean admitOnExecution;
    private final Instrumentation admission = new Admission();
    private final Instrumentation schemas = new SchemaRecording();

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
        // whether good-faith introspection applies, which tightens the validation of introspection
        Key key = new Key(query, context.get(ParserOptions.class), context.get(QueryComplexityLimits.KEY),
                GoodFaithIntrospection.isEnabled(context), new SchemaReference(schema));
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
     * Records the schema that the execution of an input on this thread executes against.
     *
     * @param input  the input of the execution
     * @param schema its schema
     */
    static void record(ExecutionInput input, GraphQLSchema schema) {
        Object recorded = RECORDED.get();
        // a recording of another input that no execution took, as of a GraphQL with another
        // document provider, is replaced: an execution takes only the schema of its own input
        boolean overlapping = recorded == OVERLAPPING || recorded instanceof RecordedSchema other && other.input() == input;
        RECORDED.set(overlapping ? OVERLAPPING : new RecordedSchema(input, schema));
    }

    /**
     * @return what is recorded on this thread, and not taken yet, if anything
     */
    static @Nullable Object recordedOnThread() {
        return RECORDED.get();
    }

    /**
     * @return the schema recorded on this thread for this execution of the input, which is
     * taken, or {@code null} if none was
     */
    private static @Nullable GraphQLSchema recordedSchema(ExecutionInput executionInput) {
        Object recorded = RECORDED.get();
        RECORDED.remove();
        // the input itself, rather than its execution id, which an application may give several
        // executions
        return recorded instanceof RecordedSchema schema && schema.input() == executionInput ? schema.schema() : null;
    }

    /**
     * A document and the settings it was parsed and validated under.
     *
     * @param document the document
     * @param parserOptions the parser options of the request, if any
     * @param limits the validation limits of the request, if any
     * @param goodFaithIntrospection whether good-faith introspection applied to its validation
     * @param schema the schema it was validated against
     */
    private record Key(String document, @Nullable Object parserOptions, @Nullable Object limits,
                       boolean goodFaithIntrospection, SchemaReference schema) {

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other
                    && document.equals(other.document)
                    && settingsEqual(parserOptions, other.parserOptions)
                    && settingsEqual(limits, other.limits)
                    && goodFaithIntrospection == other.goodFaithIntrospection
                    && schema.equals(other.schema);
        }

        @Override
        public int hashCode() {
            return (((document.hashCode() * 31 + settingsHash(parserOptions)) * 17 + settingsHash(limits)) * 13
                    + Boolean.hashCode(goodFaithIntrospection)) * 11 + schema.hashCode();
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
     * The schema that an execution executes against, and its input, which GraphQL Java gives both
     * the instrumentation and the document provider. Both are held weakly: the execution holds
     * them until it takes the recording, and a recording that no execution takes, as when its
     * result completes on another thread that cannot remove it, does not keep them once the
     * execution ends.
     */
    static final class RecordedSchema {
        private final WeakReference<ExecutionInput> input;
        private final WeakReference<GraphQLSchema> schema;

        RecordedSchema(ExecutionInput input, GraphQLSchema schema) {
            this.input = new WeakReference<>(input);
            this.schema = new WeakReference<>(schema);
        }

        /**
         * @return the input of the execution, or {@code null} once it is collected
         */
        @Nullable ExecutionInput input() {
            return input.get();
        }

        /**
         * @return its schema, or {@code null} once it is collected
         */
        @Nullable GraphQLSchema schema() {
            return schema.get();
        }
    }

    /**
     * Records the schema that a request executes against: that of the {@link graphql.GraphQL} that
     * executes it, which may be derived from the bean for another schema, or the one another
     * instrumentation selected. It is recorded on the thread of the execution, which takes it
     * when it asks for its document, right after, for a copy of the input that only this
     * execution has, and for an interceptor that asked for it with {@link ExecutionSchema}.
     */
    private static final class SchemaRecording extends SimplePerformantInstrumentation {

        @Override
        public ExecutionInput instrumentExecutionInput(ExecutionInput executionInput, InstrumentationExecutionParameters parameters,
                                                       @Nullable InstrumentationState state) {
            // the copy shares the input's cancellation, and is what the execution instruments
            // its schema and asks for its document with, as this instrumentation is chained last
            return executionInput.transform(builder -> { });
        }

        @Override
        public CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult executionResult,
                                                                            InstrumentationExecutionParameters parameters,
                                                                            @Nullable InstrumentationState state) {
            if (RECORDED.get() instanceof RecordedSchema recorded && recorded.input() == parameters.getExecutionInput()) {
                // not taken, as by another document provider
                RECORDED.remove();
            }
            return CompletableFuture.completedFuture(executionResult);
        }

        @Override
        public GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters,
                                              @Nullable InstrumentationState state) {
            record(parameters.getExecutionInput(), schema);
            ExecutionSchema.record(parameters.getGraphQLContext(), schema);
            return schema;
        }
    }

    /**
     * Records the schema that a request executes against only for an interceptor that asked for
     * it with {@link ExecutionSchema}, for a {@link graphql.GraphQL} whose documents are not
     * cached: nothing takes a schema recorded for the cache, which would keep it, and its input,
     * reachable from the thread.
     */
    private static final class ExecutionSchemaRecording extends SimplePerformantInstrumentation {

        @Override
        public GraphQLSchema instrumentSchema(GraphQLSchema schema, InstrumentationExecutionParameters parameters,
                                              @Nullable InstrumentationState state) {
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
