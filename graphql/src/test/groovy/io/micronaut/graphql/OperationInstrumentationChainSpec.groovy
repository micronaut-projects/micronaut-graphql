package io.micronaut.graphql

import graphql.ExecutionInput
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.execution.instrumentation.ChainedInstrumentation
import graphql.execution.instrumentation.ExecuteObjectInstrumentationContext
import graphql.execution.instrumentation.FieldFetchingInstrumentationContext
import graphql.execution.instrumentation.Instrumentation
import graphql.execution.instrumentation.InstrumentationContext
import graphql.execution.instrumentation.InstrumentationState
import graphql.execution.instrumentation.SimpleInstrumentationContext
import graphql.execution.instrumentation.SimplePerformantInstrumentation
import graphql.execution.instrumentation.parameters.InstrumentationCreateStateParameters
import graphql.execution.instrumentation.parameters.InstrumentationExecuteOperationParameters
import graphql.execution.instrumentation.parameters.InstrumentationExecutionParameters
import graphql.execution.instrumentation.parameters.InstrumentationExecutionStrategyParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldCompleteParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldFetchParameters
import graphql.execution.instrumentation.parameters.InstrumentationFieldParameters
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

class OperationInstrumentationChainSpec extends Specification {

    static final String QUERY = "{ books { title } }"

    void "every instrumentation takes part in the operation, and only the first ones in its fields: #kind"() {
        given:
        List<String> calls = []
        def first = new Recording("first", calls)
        def second = new Recording("second", calls)
        def limits = new Recording("limits", calls)
        def cache = new Recording("cache", calls)
        def chain = new OperationInstrumentationChain(chained ? new ChainedInstrumentation([first, second]) : first, [limits, cache])

        when:
        ExecutionResult result = graphQL(chain).execute(ExecutionInput.newExecutionInput(QUERY).build())

        then:
        result.errors.empty
        result.data == [books: [[title: "Excession"], [title: "Inversions"]]]

        and: "the hooks of an operation are called in order, those that follow included"
        names.every { name -> calls.count("$name createState" as String) == 1 }
        calls.findAll { it.endsWith("beginExecution") } == names.collect { "$it beginExecution" as String }
        calls.findAll { it.endsWith("beginExecuteOperation") } == names.collect { "$it beginExecuteOperation" as String }
        calls.findAll { it.endsWith("completed") } == names.collect { "$it completed" as String }
        calls.findAll { it.endsWith("instrumentExecutionResult") } == names.collect { "$it instrumentExecutionResult" as String }

        and: "those of a field are called on the first ones, in order, and on no other"
        ["beginFieldExecution", "beginFieldFetching", "instrumentDataFetcher", "beginFieldCompletion"].every { hook ->
            calls.findAll { it.endsWith(" $hook") } == ((1..3).collectMany { fields.collect { name -> "$name $hook" as String } })
        }
        calls.findAll { it.endsWith("beginFieldListCompletion") } == fields.collect { "$it beginFieldListCompletion" as String }
        calls.findAll { it.endsWith("beginExecuteObject") } == (1..2).collectMany { fields.collect { name -> "$name beginExecuteObject" as String } }

        and: "each with the state that it created for the execution"
        !calls.any { it.contains("another state") }

        where:
        kind         | chained | fields              | names
        "one"        | false   | ["first"]           | ["first", "limits", "cache"]
        "a chain"    | true    | ["first", "second"] | ["first", "second", "limits", "cache"]
    }

    void "the chain gives its instrumentations without the chain that the first ones are in"() {
        given:
        def a = new Recording("a", [])
        def b = new Recording("b", [])
        def c = new Recording("c", [])
        def subclass = new ChainedInstrumentation([a, b]) { }

        expect:
        new OperationInstrumentationChain(new ChainedInstrumentation([a, b]), [c]).instrumentations == [a, b, c]
        new OperationInstrumentationChain(a, [c]).instrumentations == [a, c]
        new OperationInstrumentationChain(new OperationInstrumentationChain(a, [b]), [c]).instrumentations == [a, b, c]

        and: "a subclass is kept whole, as it may change what its instrumentations see"
        new OperationInstrumentationChain(subclass, [c]).instrumentations == [subclass, c]
    }

    void "the instrumentations that follow by default have no hook of a field"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": "OperationInstrumentationChainSpec", "graphql.execution.limits.max-depth": 5, "graphql.execution.limits.max-complexity": 50])
        def chain = context.getBean(GraphQL).instrumentation as OperationInstrumentationChain

        when:
        List<Instrumentation> following = chain.instrumentations.findAll { !(it instanceof OperationTypeInstrumentation) }

        then:
        following.size() >= 2
        following.every { instrumentation ->
            instrumentation.class.methods.findAll { it.name ==~ /beginField.*|instrumentDataFetcher|beginExecuteObject|beginDeferredField/ }
                    .every { it.declaringClass in [Instrumentation, SimplePerformantInstrumentation] }
        }

        and: "the chain does not change a document either, so it does not turn the document cache off"
        !GraphQLBeanCreatedEventListener.instrumentsDocumentAndVariables(chain)

        cleanup:
        context.close()
    }

    void "the timeouts of fields are called for data fetchers only, and so may have no other hook of a field"() {
        given:
        ApplicationContext context = ApplicationContext.run(["spec.name": "OperationInstrumentationChainSpec", "graphql.execution.field-timeout": "5s"])
        def chain = context.getBean(GraphQL).instrumentation as OperationInstrumentationChain
        def timeouts = chain.instrumentations.last()

        expect:
        timeouts instanceof FieldTimeoutInstrumentation
        timeouts.class.declaredMethods.findAll { it.name ==~ /begin.*|instrument.*/ && !it.synthetic }*.name == ["instrumentDataFetcher"]

        cleanup:
        context.close()
    }

    private static GraphQL graphQL(Instrumentation instrumentation) {
        def wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query") { it.dataFetcher("books") { [[title: "Excession"], [title: "Inversions"]] } }
                .build()
        def schema = new SchemaGenerator().makeExecutableSchema(new SchemaParser().parse("type Query { books: [Book!] } type Book { title: String }"), wiring)
        return GraphQL.newGraphQL(schema).instrumentation(instrumentation).build()
    }

    @Factory
    @Requires(property = "spec.name", value = "OperationInstrumentationChainSpec")
    static class BeanFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            return OperationInstrumentationChainSpec.graphQL(SimplePerformantInstrumentation.INSTANCE)
        }
    }

    static class Recording extends SimplePerformantInstrumentation {

        private final String name
        private final List<String> calls
        private State state

        Recording(String name, List<String> calls) {
            this.name = name
            this.calls = calls
        }

        static class State implements InstrumentationState {
        }

        private void call(String hook, InstrumentationState given) {
            calls << ("$name $hook${given.is(state) ? '' : ' another state'}" as String)
        }

        @Override
        InstrumentationState createState(InstrumentationCreateStateParameters parameters) {
            state = new State()
            calls << ("$name createState" as String)
            return state
        }

        @Override
        InstrumentationContext<ExecutionResult> beginExecution(InstrumentationExecutionParameters parameters, InstrumentationState state) {
            call("beginExecution", state)
            return SimpleInstrumentationContext.whenCompleted { result, error -> calls << ("$name completed" as String) }
        }

        @Override
        InstrumentationContext<ExecutionResult> beginExecuteOperation(InstrumentationExecuteOperationParameters parameters, InstrumentationState state) {
            call("beginExecuteOperation", state)
            return super.beginExecuteOperation(parameters, state)
        }

        @Override
        ExecuteObjectInstrumentationContext beginExecuteObject(InstrumentationExecutionStrategyParameters parameters, InstrumentationState state) {
            call("beginExecuteObject", state)
            return super.beginExecuteObject(parameters, state)
        }

        @Override
        InstrumentationContext<Object> beginFieldExecution(InstrumentationFieldParameters parameters, InstrumentationState state) {
            call("beginFieldExecution", state)
            return super.beginFieldExecution(parameters, state)
        }

        @Override
        FieldFetchingInstrumentationContext beginFieldFetching(InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            call("beginFieldFetching", state)
            return super.beginFieldFetching(parameters, state)
        }

        @Override
        DataFetcher<?> instrumentDataFetcher(DataFetcher<?> dataFetcher, InstrumentationFieldFetchParameters parameters, InstrumentationState state) {
            call("instrumentDataFetcher", state)
            return dataFetcher
        }

        @Override
        InstrumentationContext<Object> beginFieldCompletion(InstrumentationFieldCompleteParameters parameters, InstrumentationState state) {
            call("beginFieldCompletion", state)
            return super.beginFieldCompletion(parameters, state)
        }

        @Override
        InstrumentationContext<Object> beginFieldListCompletion(InstrumentationFieldCompleteParameters parameters, InstrumentationState state) {
            call("beginFieldListCompletion", state)
            return super.beginFieldListCompletion(parameters, state)
        }

        @Override
        CompletableFuture<ExecutionResult> instrumentExecutionResult(ExecutionResult result, InstrumentationExecutionParameters parameters, InstrumentationState state) {
            call("instrumentExecutionResult", state)
            return super.instrumentExecutionResult(result, parameters, state)
        }
    }
}
