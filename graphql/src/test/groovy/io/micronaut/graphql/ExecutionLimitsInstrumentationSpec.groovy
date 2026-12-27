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
package io.micronaut.graphql

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.analysis.FieldComplexityCalculator
import graphql.analysis.FieldComplexityEnvironment
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.binding.TypeDefinitionRegistryConfigurer
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.runtime.server.EmbeddedServer
import jakarta.inject.Singleton
import spock.lang.Specification

class ExecutionLimitsInstrumentationSpec extends Specification {

    static final String SPEC = "ExecutionLimitsInstrumentationSpec"

    void "expanded fragment counting counts every spread by default"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.execution.limits.max-depth": 10,
            "graphql.execution.limits.max-complexity": 20
        ])
        Recorder recorder = context.getBean(Recorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when:
        ExecutionResult nested = executor.execute(GraphQLRequest.builder("""
            query Nested {
              node { ...F child { ...F } }
            }
            fragment F on Node { id child { id } }
        """).build()).toCompletableFuture().join()

        ExecutionResult sibling = executor.execute(GraphQLRequest.builder("""
            query Sibling {
              a: node { ...F }
              b: node { ...F }
            }
            fragment F on Node { id child { id } }
        """).build()).toCompletableFuture().join()

        then:
        nested.errors.isEmpty()
        sibling.errors.isEmpty()
        recorder.measurements.size() == 2
        recorder.measurements[0].operationName() == "Nested"
        recorder.measurements[0].depth() == 4
        recorder.measurements[0].complexity() == 8
        recorder.measurements[1].operationName() == "Sibling"
        recorder.measurements[1].depth() == 3
        recorder.measurements[1].complexity() == 8

        cleanup:
        context.close()
    }

    void "deduplicated fragment counting expands each fragment once per operation"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.execution.limits.count-fragments": "deduplicated",
            "graphql.execution.limits.max-depth": 10,
            "graphql.execution.limits.max-complexity": 20
        ])
        Recorder recorder = context.getBean(Recorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when:
        ExecutionResult nested = executor.execute(GraphQLRequest.builder("""
            query Nested {
              node { ...F child { ...F } }
            }
            fragment F on Node { id child { id } }
        """).build()).toCompletableFuture().join()

        ExecutionResult sibling = executor.execute(GraphQLRequest.builder("""
            query Sibling {
              a: node { ...F }
              b: node { ...F }
            }
            fragment F on Node { id child { id } }
        """).build()).toCompletableFuture().join()

        then:
        nested.errors.isEmpty()
        sibling.errors.isEmpty()
        recorder.measurements[0].depth() == 3
        recorder.measurements[0].complexity() == 5
        recorder.measurements[1].complexity() == 5

        cleanup:
        context.close()
    }

    void "deep DAG fragment bomb completes quickly without overflow and is rejected"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.execution.limits.max-depth": 100,
            "graphql.execution.limits.max-complexity": 500
        ])
        Recorder recorder = context.getBean(Recorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)
        // 15 levels = ~65k expanded fields, below graphql-java's 100k field validation cap
        StringBuilder doc = new StringBuilder("query Bomb { node { ...F0 } }\n")
        for (int i = 0; i < 14; i++) {
            doc.append("fragment F").append(i).append(" on Node { a: child { ...F").append(i + 1)
                .append(" } b: child { ...F").append(i + 1).append(" } }\n")
        }
        doc.append("fragment F14 on Node { id }\n")

        when:
        long startNanos = System.nanoTime()
        ExecutionResult result = executor.execute(GraphQLRequest.builder(doc.toString()).build())
            .toCompletableFuture().join()
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        then:
        elapsedMs < 2000
        !result.errors.isEmpty()
        result.errors[0].message.contains("maximum query complexity exceeded")
        recorder.measurements.size() == 1
        recorder.measurements[0].complexity() > 500
        recorder.measurements[0].complexityExceeded()
        !recorder.measurements[0].complexityObserveOnly()

        cleanup:
        context.close()
    }

    void "memoised expanded complexity clamps huge fragment DAG to Integer.MAX_VALUE without overflow"() {
        given:
        StringBuilder doc = new StringBuilder("query Bomb { node { ...F0 } }\n")
        for (int i = 0; i < 40; i++) {
            doc.append("fragment F").append(i).append(" on Node { a: child { ...F").append(i + 1)
                .append(" } b: child { ...F").append(i + 1).append(" } }\n")
        }
        doc.append("fragment F40 on Node { id }\n")
        def parsed = new graphql.parser.Parser().parseDocument(doc.toString())
        def op = parsed.getDefinitionsOfType(graphql.language.OperationDefinition)[0]
        def frags = parsed.getDefinitionsOfType(graphql.language.FragmentDefinition).collectEntries { [(it.name): it] }

        when:
        long startNanos = System.nanoTime()
        int complexity = UnweightedMeasure.complexity(frags, { true }, true).of(op.selectionSet)
        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L

        then:
        elapsedMs < 500
        complexity == Integer.MAX_VALUE
    }

    void "observe-only mode allows exceeding queries and notifies listeners"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.execution.limits.max-depth": 2,
            "graphql.execution.limits.max-complexity": 3,
            "graphql.execution.limits.observe-only": "true"
        ])
        Recorder recorder = context.getBean(Recorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder("""
            query Deep { node { id child { id child { id } } } }
        """).build()).toCompletableFuture().join()

        then:
        result.errors.isEmpty()
        result.getData() != null
        recorder.measurements.size() == 1
        def m = recorder.measurements[0]
        m.depth() == 4
        m.maxDepth() == 2
        m.depthExceeded()
        m.depthObserveOnly()
        m.complexity() == 6
        m.maxComplexity() == 3
        m.complexityExceeded()
        m.complexityObserveOnly()

        cleanup:
        context.close()
    }

    void "observe-only-depth allows depth while still enforcing complexity"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "graphql.execution.limits.max-depth": 2,
            "graphql.execution.limits.max-complexity": 4,
            "graphql.execution.limits.observe-only-depth": "true"
        ])
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder("""
            query TooComplex { node { id child { id child { id } } } }
        """).build()).toCompletableFuture().join()

        then:
        !result.errors.isEmpty()
        result.errors[0].message.contains("maximum query complexity exceeded")

        cleanup:
        context.close()
    }

    void "FieldComplexityCalculator weights list fields by page size argument"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.weighted": "true",
            "graphql.execution.limits.max-complexity": 50
        ])
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when:
        ExecutionResult allowed = executor.execute(GraphQLRequest.builder("{ items(first: 10) { id } }").build())
            .toCompletableFuture().join()
        ExecutionResult rejected = executor.execute(GraphQLRequest.builder("{ items(first: 50) { id } }").build())
            .toCompletableFuture().join()

        then:
        allowed.errors.isEmpty()
        !rejected.errors.isEmpty()
        rejected.errors[0].message.contains("maximum query complexity exceeded")

        cleanup:
        context.close()
    }

    void "what @skip and @include leave out is not measured: #counting fragments, calculator #weighted"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.weighted": weighted,
            "graphql.execution.limits.count-fragments": counting,
            "graphql.execution.limits.max-depth": 3,
            "graphql.execution.limits.max-complexity": 5
        ])
        Recorder recorder = context.getBean(Recorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)
        // the first spread of F, which is left out, does not count as its use
        String document = """
            query Conditional(\$more: Boolean = false) {
              a: node { ...F @include(if: \$more) }
              node {
                id
                child @include(if: \$more) { child { id } }
                ... @include(if: \$more) { child { child { id } } }
                ...F
                ...Deep @include(if: \$more)
              }
            }
            fragment F on Node { id child @skip(if: true) { child { id } } }
            fragment Deep on Node { child { child { id } } }
        """

        when:
        ExecutionResult without = executor.execute(GraphQLRequest.builder(document).build()).toCompletableFuture().join()
        ExecutionResult with = executor.execute(GraphQLRequest.builder(document).variables([more: true]).build()).toCompletableFuture().join()

        then:
        without.errors.isEmpty()
        recorder.measurements[0].depth() == 2
        recorder.measurements[0].complexity() == 4

        and:
        with.errors[0].message == "maximum query depth exceeded 4 > 3"
        recorder.measurements[1].complexityExceeded()

        cleanup:
        context.close()

        where:
        [counting, weighted] << [["expanded", "deduplicated"], ["false", "true"]].combinations()
    }

    void "a FieldComplexityCalculator is given the schema default of an argument that is omitted"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.weighted": "true",
            "graphql.execution.limits.max-complexity": 50
        ])
        Recorder recorder = context.getBean(Recorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when:
        List<ExecutionResult> results = ["{ page { id } }", "{ page(first: 10) { id } }"].collect {
            executor.execute(GraphQLRequest.builder(it).build()).toCompletableFuture().join()
        }

        then:
        results.every { it.errors.isEmpty() }
        recorder.measurements*.complexity() == [11, 11]

        cleanup:
        context.close()
    }

    void "a field whose arguments a variable makes invalid fails alone, and counts one and the fields below it: #field"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.weighted": "true",
            "graphql.execution.limits.max-complexity": 5
        ])
        Recorder recorder = context.getBean(Recorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when: "the document is valid, as the variable has a default, but the variable is null"
        ExecutionResult result = executor.execute(GraphQLRequest.builder("query(\$n: Int = 5) { $field { id } node { id } }")
            .variables([n: null]).build()).toCompletableFuture().join()

        then:
        result.getData() == [(name): null, node: [id: "1"]]
        result.errors*.path == [[name]]
        recorder.measurements*.complexity() == [4]

        cleanup:
        context.close()

        where:
        field                        | name
        "limited(first: \$n)"        | "limited"
        "within(limit: { n: \$n })"  | "within"
    }

    void "the fields below one whose arguments are invalid, and which its data fetcher does not read, are limited: #selection, #limit"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.weighted": "true",
            "graphql.execution.limits.max-complexity": limit
        ])
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder("query(\$n: Int = 5) { unread(first: \$n) { $selection } }")
            .variables([n: null]).build()).toCompletableFuture().join()

        then:
        result.errors*.message == errors
        result.getData() == data

        cleanup:
        context.close()

        where:
        selection                | limit | errors                                        | data
        "id child { id }"        | 4     | []                                            | [unread: [id: "1", child: [id: "2"]]]
        "id child { id }"        | 3     | ["maximum query complexity exceeded 4 > 3"]   | null
        "sized(first: 20) { id }" | 22    | []                                            | [unread: [sized: [id: "2"]]]
        "sized(first: 20) { id }" | 21    | ["maximum query complexity exceeded 22 > 21"] | null
    }

    void "a FieldComplexityCalculator is not given a field whose arguments are invalid as the parent of another: observe-only #observeOnly"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.unboxing": "true",
            "graphql.execution.limits.max-complexity": 50,
            "graphql.execution.limits.observe-only": observeOnly
        ])
        Recorder recorder = context.getBean(Recorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when: "the fields of a fragment are below a field with invalid arguments, and below one with valid ones"
        ExecutionResult result = executor.execute(GraphQLRequest.builder("""
            query(\$n: Int = 5) { limited(first: \$n) { ...Fields } page(first: 10) { ...Fields } node { id } }
            fragment Fields on Node { id child { id } }
            """).variables([n: null]).build()).toCompletableFuture().join()

        then: "a field below the page counts ten"
        result.getData() == [limited: null, page: [[id: "1", child: null]], node: [id: "1"]]
        result.errors*.path == [["limited"]]
        recorder.measurements*.complexity() == [(1 + 1 + 2) + (1 + 10 + 11) + 2]

        cleanup:
        context.close()

        where:
        observeOnly << [true, false]
    }

    void "a FieldComplexityCalculator can weight the fields of a fragment by the fields around each spread"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.parent-weighted": "true",
            "graphql.execution.limits.max-complexity": 1000
        ])
        Recorder recorder = context.getBean(Recorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)

        when: "the document spreads the fragments, or repeats their fields"
        List<ExecutionResult> results = [
            """
            { node { ...Outer } items(first: 100) { ...Outer } }
            fragment Outer on Node { ...Inner }
            fragment Inner on Node { id child { id } }
            """,
            "{ node { id child { id } } items(first: 100) { id child { id } } }"
        ].collect { executor.execute(GraphQLRequest.builder(it).build()).toCompletableFuture().join() }

        then: "the fields of items cost 100 each, whichever spread comes first"
        results.every { it.errors.isEmpty() }
        recorder.measurements*.complexity() == [206, 206]

        cleanup:
        context.close()
    }

    void "an operation that takes too many selections to measure is as complex as can be"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.parent-weighted": "true",
            "graphql.execution.limits.max-depth": 0,
            "graphql.execution.limits.max-complexity": 1000
        ])
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)
        // 98,303 fields, which GraphQL Java accepts, and 65,535 spreads
        int levels = 15
        String fragments = (0..<levels).collect {
            "fragment F$it on Node { a: child { ...F${it + 1} } b: child { ...F${it + 1} } }"
        }.join("\n")

        when:
        ExecutionResult result = executor.execute(GraphQLRequest.builder(
            "{ node { ...F0 } } $fragments fragment F$levels on Node { id }").build())
            .toCompletableFuture().join()

        then:
        result.errors[0].message == "maximum query complexity exceeded $Integer.MAX_VALUE > 1000"

        cleanup:
        context.close()
    }

    void "a listener can see which request was measured"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.request-recorder": "true"
        ])
        RequestRecorder recorder = context.getBean(RequestRecorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)
        GraphQLRequest request = GraphQLRequest.builder("query Named { node { id } }").build()

        when:
        ExecutionResult result = executor.execute(request).toCompletableFuture().join()

        then:
        result.errors.isEmpty()
        recorder.inputs.Named.graphQLContext.get(GraphQLRequest).is(request)

        cleanup:
        context.close()
    }

    void "a measurement that is logged does not show the variables of the request"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.request-recorder": "true"
        ])
        RequestRecorder recorder = context.getBean(RequestRecorder)
        GraphQLExecutor executor = context.getBean(GraphQLExecutor)
        GraphQLRequest request = GraphQLRequest.builder("query Named { node { id } }")
            .variables([password: "hunter2"])
            .build()

        when:
        executor.execute(request).toCompletableFuture().join()

        then:
        recorder.inputs.Named.rawVariables.password == "hunter2"
        recorder.logged.Named.startsWith('GraphQLProtectionMeasurement[operationName=Named, operationType=QUERY, depth=')
        !recorder.logged.Named.contains("hunter2")

        cleanup:
        context.close()
    }

    void "a listener is also called for an execution of the GraphQL bean itself, whose input holds no request"() {
        given:
        ApplicationContext context = ApplicationContext.run([
            "spec.name": SPEC,
            "spec.request-recorder": "true"
        ])

        when:
        context.getBean(GraphQL).execute(ExecutionInput.newExecutionInput("query Direct { node { id } }").build())

        then:
        ExecutionInput measured = context.getBean(RequestRecorder).inputs.Direct
        !measured.graphQLContext.hasKey(GraphQLRequest)
        !measured.graphQLContext.hasKey(HttpRequest)

        cleanup:
        context.close()
    }

    void "over HTTP the input of a listener holds the HTTP request"() {
        given:
        EmbeddedServer server = ApplicationContext.run(EmbeddedServer, [
            "spec.name": SPEC,
            "spec.request-recorder": "true"
        ])
        HttpClient client = server.applicationContext.createBean(HttpClient, server.URL)

        when:
        client.toBlocking().retrieve(HttpRequest.POST("/graphql", [query: "query Named { node { id } }"])
            .header("X-Client", "books"))

        then:
        server.applicationContext.getBean(RequestRecorder).inputs.Named.graphQLContext.get(HttpRequest)
            .headers.get("X-Client") == "books"

        cleanup:
        client.close()
        server.close()
    }

    @Singleton
    @Requires(property = "spec.request-recorder", value = "true")
    static class RequestRecorder implements GraphQLProtectionListener {
        final Map<String, ExecutionInput> inputs = [:]
        final Map<String, String> logged = [:]

        @Override
        void onMeasured(GraphQLProtectionMeasurement measurement) {
            inputs[measurement.operationName()] = measurement.executionInput()
            logged[measurement.operationName()] = measurement.toString()
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Recorder implements GraphQLProtectionListener {
        final List<GraphQLProtectionMeasurement> measurements = []

        @Override
        void onMeasured(GraphQLProtectionMeasurement measurement) {
            measurements << measurement
        }
    }

    @Singleton
    @Requires(property = "spec.weighted", value = "true")
    static class WeightedCalculator implements FieldComplexityCalculator {
        @Override
        int calculate(FieldComplexityEnvironment env, int childComplexity) {
            Object first = env.getArguments().get("first")
            if (first instanceof Number n) {
                long total = (long) Math.max(1, n.intValue()) * Math.max(1, childComplexity) + 1L
                return total > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) total
            }
            return (int) Math.min(Integer.MAX_VALUE, 1L + childComplexity)
        }
    }

    /**
     * Weights a field by the size of the page it is on.
     */
    @Singleton
    @Requires(property = "spec.parent-weighted", value = "true")
    static class ParentWeightedCalculator implements FieldComplexityCalculator {
        @Override
        int calculate(FieldComplexityEnvironment env, int childComplexity) {
            Object first = env.parentEnvironment?.arguments?.get("first")
            return (int) Math.min(Integer.MAX_VALUE, (first instanceof Number ? first.longValue() : 1L) + childComplexity)
        }
    }

    /**
     * Weights a field by the size of the page it is on, which has a size if its schema declares it.
     */
    @Singleton
    @Requires(property = "spec.unboxing", value = "true")
    static class UnboxingCalculator implements FieldComplexityCalculator {
        @Override
        int calculate(FieldComplexityEnvironment env, int childComplexity) {
            FieldComplexityEnvironment parent = env.parentEnvironment
            int size = parent?.fieldDefinition?.getArgument("first") == null ? 1 : ((Integer) parent.arguments.get("first")).intValue()
            return size + childComplexity
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query {
                    node: Node
                    items(first: Int!): [Node!]!
                    page(first: Int = 10): [Node!]!
                    limited(first: Int! = 1): Node
                    within(limit: Limit): Node
                    unread(first: Int! = 1): Node
                }
                input Limit { n: Int! = 1 }
                type Node {
                    id: ID!
                    child: Node
                    sized(first: Int!): Node
                }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {
        @Query
        Map<String, Object> node() {
            return [id: "1", child: [id: "2", child: [id: "3"]], sized: [id: "2"]]
        }

        @Query
        List<Map<String, Object>> page(int first) {
            return [[id: "1"]]
        }

        @Query
        Map<String, Object> limited(int first) {
            return node()
        }

        @Query
        Map<String, Object> within(Map<String, Object> limit) {
            return node()
        }

        @Query
        Map<String, Object> unread() {
            return node()
        }

        @Query
        List<Map<String, Object>> items(int first) {
            return [[id: "1"]]
        }
    }
}
