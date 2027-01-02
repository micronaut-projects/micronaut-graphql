package io.micronaut.graphql

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import graphql.ExecutionResult
import graphql.GraphQL
import graphql.GraphQLContext
import graphql.GraphQLError
import graphql.schema.DataFetcher
import graphql.schema.DataFetchingEnvironment
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import org.slf4j.LoggerFactory
import reactor.core.Disposable
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class InFlightFetchCancellationSpec extends Specification {

    static final AtomicReference<CompletableFuture<String>> PENDING = new AtomicReference<>()
    static final AtomicReference<GraphQLContext> CONTEXT = new AtomicReference<>()
    static volatile CountDownLatch STARTED = new CountDownLatch(1)
    static volatile CountDownLatch PUBLISHER_CANCELLED = new CountDownLatch(1)
    static volatile CountDownLatch INTERRUPTED = new CountDownLatch(1)
    static final List<String> RESOLVED = new CopyOnWriteArrayList<>()
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool()

    @AutoCleanup
    ApplicationContext context

    PollingConditions conditions = new PollingConditions(timeout: 5)

    def setup() {
        PENDING.set(null)
        CONTEXT.set(null)
        RESOLVED.clear()
        STARTED = new CountDownLatch(1)
        PUBLISHER_CANCELLED = new CountDownLatch(1)
        INTERRUPTED = new CountDownLatch(1)
    }

    def cleanupSpec() {
        EXECUTOR.shutdownNow()
    }

    void "the pending future that a data fetcher returned is cancelled when the request #description"() {
        given:
        start(timeout)

        when:
        CompletableFuture<ExecutionResult> result = executeUntilFetching("{ pending }")
        if (cancel) {
            result.cancel(false)
        }

        then:
        conditions.eventually {
            assert PENDING.get().cancelled
        }
        cancel ? result.cancelled : result.get(5, TimeUnit.SECONDS).errors*.errorType == [GraphQLErrorType.TIMEOUT]

        where:
        description    | timeout | cancel
        "times out"    | "300ms" | false
        "is cancelled" | "30s"   | true
        "is cancelled" | null    | true
    }

    void "the subscription to a Publisher that a data fetcher returned is cancelled when the request #description"() {
        given:
        start(timeout)

        when:
        CompletableFuture<ExecutionResult> result = executeUntilFetching("{ publisher }")
        if (cancel) {
            result.cancel(false)
        }

        then:
        PUBLISHER_CANCELLED.await(5, TimeUnit.SECONDS)

        where:
        description    | timeout | cancel
        "times out"    | "300ms" | false
        "is cancelled" | null    | true
    }

    void "a data fetcher whose task blocks on an executor is interrupted when the request #description"() {
        given:
        start(timeout)

        when:
        CompletableFuture<ExecutionResult> result = executeUntilFetching("{ offloaded }")
        if (cancel) {
            result.cancel(false)
        }

        then:
        INTERRUPTED.await(5, TimeUnit.SECONDS)

        where:
        description    | timeout | cancel
        "times out"    | "300ms" | false
        "is cancelled" | null    | true
    }

    void "cancelling a subscription cancels the pending future of the event that is being executed"() {
        given:
        start(null)

        when:
        ExecutionResult result = execute("subscription { tick { pending } }").get(5, TimeUnit.SECONDS)
        List<ExecutionResult> received = new CopyOnWriteArrayList<>()
        Disposable subscription = Flux.from(result.getData() as Publisher<ExecutionResult>).subscribe { received.add(it) }
        assert STARTED.await(5, TimeUnit.SECONDS)
        subscription.dispose()

        then:
        conditions.eventually {
            assert PENDING.get().cancelled
        }

        and: "the event that the cancelled fetch completes is not delivered"
        received.isEmpty()
    }

    void "the errors of the event that cancelling a subscription completes are neither resolved nor logged"() {
        given:
        start(null)
        Logger logger = (Logger) LoggerFactory.getLogger(GraphQLErrorMapper)
        ListAppender<ILoggingEvent> appender = new ListAppender<>()
        appender.start()
        logger.addAppender(appender)

        when:
        ExecutionResult result = execute("subscription { ticks { pending } }").get(5, TimeUnit.SECONDS)
        List<ExecutionResult> received = new CopyOnWriteArrayList<>()
        Disposable subscription = Flux.from(result.getData() as Publisher<ExecutionResult>).subscribe { received.add(it) }
        assert STARTED.await(5, TimeUnit.SECONDS)

        then: "an event that fails while someone subscribes to it reports its error"
        conditions.eventually {
            assert received.size() == 1
        }
        received[0].errors*.message == ["Internal server error"]
        RESOLVED == ["failed"]
        appender.list.size() == 1

        when:
        subscription.dispose()

        then:
        conditions.eventually {
            assert PENDING.get().cancelled
        }
        received.size() == 1
        RESOLVED == ["failed"]
        appender.list.size() == 1

        cleanup:
        logger.detachAppender(appender)
    }

    void "a pending value that cannot be cancelled does not keep the others from being cancelled"() {
        given:
        InFlightFetches fetches = new InFlightFetches()
        List<CompletableFuture<String>> cancellable = (1..5).collect { new CompletableFuture<String>() }

        when: "the values are cancelled in no particular order"
        cancellable.each {
            fetches.track(it, true)
            fetches.track(uncancellable(failure), true)
        }
        fetches.cancel()

        then:
        noExceptionThrown()
        cancellable.every { it.cancelled }
        fetches.empty

        when: "a data fetcher returns such a value after that"
        CompletableFuture<String> late = uncancellable(failure)

        then:
        fetches.track(late, true).is(late)
        fetches.empty

        where:
        failure << [new IllegalStateException("not now"), new NoClassDefFoundError("test/Missing")]
    }

    void "a request that completes leaves no pending value registered"() {
        given:
        start(timeout)

        when:
        ExecutionResult result = execute("{ quick }").get(5, TimeUnit.SECONDS)

        then:
        result.data == [quick: "done"]

        and: "the value is removed when it completes, but after the request that waited for it"
        conditions.eventually {
            assert (CONTEXT.get().get(InFlightFetches.KEY) as InFlightFetches).isEmpty()
        }

        where:
        timeout << [null, "30s"]
    }

    private void start(String timeout) {
        Map<String, Object> properties = ["spec.name": InFlightFetchCancellationSpec.simpleName]
        if (timeout != null) {
            properties["graphql.execution.timeout"] = timeout
        }
        context = ApplicationContext.run(properties)
        // Warm up the lazy GraphQL bean so schema building does not consume tight test timeouts.
        context.getBean(GraphQL)
    }

    /**
     * Executes a request until its data fetcher has started. On a busy machine a request can time out
     * before that, with nothing to cancel, and is executed again.
     */
    private CompletableFuture<ExecutionResult> executeUntilFetching(String document) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            CompletableFuture<ExecutionResult> result = execute(document)
            while (!result.done && System.nanoTime() < deadline) {
                if (STARTED.await(10, TimeUnit.MILLISECONDS)) {
                    return result
                }
            }
            if (STARTED.count == 0) {
                return result
            }
        }
        throw new IllegalStateException("The data fetcher of $document did not start within 10 seconds")
    }

    private CompletableFuture<ExecutionResult> execute(String document) {
        return context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(document).build()).toCompletableFuture()
    }

    private static CompletableFuture<String> uncancellable(Throwable failure) {
        new CompletableFuture<String>() {
            @Override
            boolean cancel(boolean mayInterruptIfRunning) {
                throw failure
            }
        }
    }

    private static CompletableFuture<String> pending() {
        CompletableFuture<String> future = new CompletableFuture<>()
        PENDING.set(future)
        STARTED.countDown()
        return future
    }

    @Factory
    @Requires(property = "spec.name", value = "InFlightFetchCancellationSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("""
                type Query { pending: String, publisher: String, offloaded: String, quick: String }
                type Subscription { tick: Tick, ticks: Tick }
                type Tick { pending: String }
            """)
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("pending", { pending() } as DataFetcher)
                            .dataFetcher("publisher", {
                                STARTED.countDown()
                                Mono.never().doOnCancel { PUBLISHER_CANCELLED.countDown() }
                            } as DataFetcher)
                            .dataFetcher("offloaded", {
                                // a data fetcher that runs a blocking call on an executor, and
                                // cancels the task, with interruption, when its future is cancelled
                                CompletableFuture<String> future = new CompletableFuture<>()
                                Future<?> task = EXECUTOR.submit {
                                    STARTED.countDown()
                                    try {
                                        Thread.sleep(10_000)
                                        future.complete("awake")
                                    } catch (InterruptedException e) {
                                        INTERRUPTED.countDown()
                                    }
                                }
                                future.whenComplete { r, e -> task.cancel(true) }
                                future
                            } as DataFetcher)
                            .dataFetcher("quick", { DataFetchingEnvironment environment ->
                                CONTEXT.set(environment.graphQlContext)
                                CompletableFuture.supplyAsync({ "done" }, EXECUTOR)
                            } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Subscription")
                            .dataFetcher("tick", { Flux.just([:]).concatWith(Flux.never()) } as DataFetcher)
                            .dataFetcher("ticks", { Flux.just([failed: true], [:]).concatWith(Flux.never()) } as DataFetcher))
                    .type(TypeRuntimeWiring.newTypeWiring("Tick")
                            .dataFetcher("pending", { DataFetchingEnvironment environment ->
                                if (environment.source.failed) {
                                    throw new IllegalStateException("failed")
                                }
                                pending()
                            } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "InFlightFetchCancellationSpec")
    static class RecordingResolver implements GraphQLExceptionResolver {

        @Override
        GraphQLError resolve(Throwable exception, GraphQLError error) {
            RESOLVED.add(exception.message)
            return null
        }
    }
}
