package io.micronaut.graphql

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.preparsed.PreparsedDocumentEntry
import graphql.parser.Parser
import graphql.schema.GraphQLSchema
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.TimeUnit
import java.util.function.Function

class DocumentCacheSpec extends Specification {

    @AutoCleanup
    ApplicationContext context

    void "the document cache is bounded by the total length of its documents, and by their number"() {
        given:
        // 40 characters each
        List<String> documents = (0..<10).collect { "{ field${it} hello hello hello hello }".padRight(40) }

        when: "documents of 40 characters fill a cache of 100 characters"
        CachingPreparsedDocumentProvider byWeight = new CachingPreparsedDocumentProvider(1000, 100, 65_536, false)
        documents.each { cache(byWeight, it) }

        then: "it holds as many as their length allows"
        byWeight.size() == 2
        byWeight.weightedSize() <= 100

        when: "short documents fill a cache of 3 documents"
        CachingPreparsedDocumentProvider bySize = new CachingPreparsedDocumentProvider(3, 1_000_000, 65_536, false)
        (0..<10).each { cache(bySize, "{ f${it} }") }

        then: "it holds no more than 3"
        bySize.size() == 3

        when: "a document is longer than the whole cache"
        CachingPreparsedDocumentProvider small = new CachingPreparsedDocumentProvider(1000, 100, 65_536, false)
        cache(small, documents[0])
        cache(small, "{ hello }".padRight(150))

        then: "it is not cached, and evicts nothing"
        small.size() == 1
    }

    void "the document cache enforces both its maximum size and its maximum weight when the weight is not divisible by the size"() {
        given: "a cache of 3 documents and 10 characters"
        CachingPreparsedDocumentProvider longer = new CachingPreparsedDocumentProvider(3, 10, 65_536, false)

        when: "three distinct documents of 4 characters are cached"
        ["{ab}", "{cd}", "{ef}"].each { cache(longer, it) }

        then: "only as many as 10 characters allow are kept"
        longer.size() == 2
        longer.weightedSize() == 8

        when: "three documents of 3 characters are cached in a new cache"
        CachingPreparsedDocumentProvider shorter = new CachingPreparsedDocumentProvider(3, 10, 65_536, false)
        ["{a}", "{b}", "{c}"].each { cache(shorter, it) }

        then: "all three fit both ceilings"
        shorter.size() == 3
        shorter.weightedSize() == 9
    }

    void "the document cache evicts the least recently used document beyond its maximum size"() {
        given: "a cache of 3 documents, heavy enough for 4"
        CachingPreparsedDocumentProvider provider = new CachingPreparsedDocumentProvider(3, 12, 65_536, false)
        List<String> parsed = []
        ["{a}", "{b}", "{c}"].each { cache(provider, it, parsed) }

        when: "{a} is used again, then a fourth is cached"
        cache(provider, "{a}", parsed)
        cache(provider, "{d}", parsed)

        then: "{a} came from the cache, and the size evicted one document"
        parsed == ["{a}", "{b}", "{c}", "{d}"]
        provider.size() == 3
        provider.weightedSize() == 9

        when: "{a}, {c} and {d} are used again"
        parsed.clear()
        ["{a}", "{c}", "{d}"].each { cache(provider, it, parsed) }

        then: "they are still cached"
        parsed.isEmpty()

        when: "{b} is used again"
        cache(provider, "{b}", parsed)

        then: "it was the one evicted"
        parsed == ["{b}"]
    }

    void "a document that the depth or complexity limits reject is not cached"() {
        given:
        context = ApplicationContext.run(["spec.name": DocumentCacheSpec.simpleName] + limit)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)
        CachingPreparsedDocumentProvider cache = context.getBean(GraphQL).preparsedDocumentProvider as CachingPreparsedDocumentProvider

        when: "a document that exceeds the limit is sent"
        ExecutionResult rejected = executor.execute(GraphQLRequest.builder("{ nested { nested { nested { hello } } } }").build())
                .toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "it is rejected, and not cached"
        rejected.errors[0].message.contains(message)
        cache.size() == 0

        when: "a document that the limits accept is sent"
        ExecutionResult accepted = executor.execute(GraphQLRequest.builder("{ hello }").build())
                .toCompletableFuture().get(5, TimeUnit.SECONDS)

        then: "it is cached once it is executed"
        accepted.data == [hello: "world"]
        cache.size() == 1

        where:
        limit                                            | message
        ["graphql.execution.limits.max-depth": "2"]      | "depth"
        ["graphql.execution.limits.max-complexity": "3"] | "complexity"
    }

    void "without limits a document is cached as soon as it is validated"() {
        given:
        context = ApplicationContext.run(["spec.name": DocumentCacheSpec.simpleName,
                                          "graphql.execution.limits.max-depth": "0",
                                          "graphql.execution.limits.max-complexity": "0"])
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)
        CachingPreparsedDocumentProvider cache = context.getBean(GraphQL).preparsedDocumentProvider as CachingPreparsedDocumentProvider

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder("{ nested { nested { nested { hello } } } }").build())
                .toCompletableFuture().get(5, TimeUnit.SECONDS)

        then:
        result.errors.isEmpty()
        cache.size() == 1
    }

    private static final GraphQLSchema SCHEMA = new SchemaGenerator().makeExecutableSchema(
            new SchemaParser().parse("type Query { a: String }"), RuntimeWiring.MOCKED_WIRING)

    private static void cache(CachingPreparsedDocumentProvider cache, String document, List<String> parsed = []) {
        Function<ExecutionInput, PreparsedDocumentEntry> parse = { ExecutionInput input ->
            parsed << input.query
            new PreparsedDocumentEntry(Parser.parse(input.query))
        }
        // the schema that the instrumentation records for the request
        ExecutionInput input = recorded(ExecutionInput.newExecutionInput().query(document)
                .build(), SCHEMA)
        cache.getDocumentAsync(input, parse).join()
    }

    @Factory
    @Requires(property = "spec.name", value = "DocumentCacheSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("type Query { hello: String, nested: Query }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            .dataFetcher("nested", { [:] } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    /**
     * Records the schema for the input as the instrumentation does for an execution.
     */
    static ExecutionInput recorded(ExecutionInput input, GraphQLSchema schema) {
        input.graphQLContext.put(CachingPreparsedDocumentProvider.SCHEMA_KEY, new CachingPreparsedDocumentProvider.RecordedSchema(input, schema))
        return input
    }

}
