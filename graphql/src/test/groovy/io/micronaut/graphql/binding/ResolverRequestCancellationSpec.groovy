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
package io.micronaut.graphql.binding

import graphql.ExecutionResult
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.format.Format
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import jakarta.inject.Singleton
import reactor.core.publisher.Mono
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.time.LocalDate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Cancelling an operation, or its timing out, cancels the resolvers it waits for.
 */
class ResolverRequestCancellationSpec extends Specification {

    static final String SPEC = "ResolverRequestCancellationSpec"

    @AutoCleanup
    ApplicationContext context

    void "a resolver that blocks on the executor is interrupted when the operation #description: #document"() {
        given:
        Api api = start(timeout)

        when:
        CompletableFuture<ExecutionResult> result = execute(document)
        assert api.started.await(5, TimeUnit.SECONDS)
        if (timeout == null) {
            result.cancel(false)
        }

        then:
        api.interrupted.await(5, TimeUnit.SECONDS)

        where:
        description    | timeout | document
        "is cancelled" | null    | "{ blocking }"
        "times out"    | "300ms" | "{ blocking }"
        "is cancelled" | null    | "{ items { batched } }"
        "times out"    | "300ms" | "{ items { batched } }"
        "is cancelled" | null    | "{ formatted }"
        "times out"    | "300ms" | "{ formatted }"
    }

    void "the CompletableFuture that a resolver returned is cancelled when the operation #description"() {
        given:
        Api api = start(timeout)

        when:
        CompletableFuture<ExecutionResult> result = execute("{ async }")
        assert api.started.await(5, TimeUnit.SECONDS)
        if (timeout == null) {
            result.cancel(false)
        }

        then:
        new PollingConditions(timeout: 5).eventually {
            assert api.future.cancelled
        }

        where:
        description    | timeout
        "is cancelled" | null
        "times out"    | "300ms"
    }

    void "the subscription to the Mono that a resolver returned is cancelled when the operation #description"() {
        given:
        Api api = start(timeout)

        when:
        CompletableFuture<ExecutionResult> result = execute("{ reactive }")
        assert api.started.await(5, TimeUnit.SECONDS)
        if (timeout == null) {
            result.cancel(false)
        }

        then:
        api.interrupted.await(5, TimeUnit.SECONDS)

        where:
        description    | timeout
        "is cancelled" | null
        "times out"    | "300ms"
    }

    private Api start(String timeout) {
        Map<String, Object> properties = ["spec.name": SPEC]
        if (timeout != null) {
            properties["graphql.execution.timeout"] = timeout
        }
        context = ApplicationContext.run(properties)
        return context.getBean(Api)
    }

    private CompletableFuture<ExecutionResult> execute(String document) {
        return context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder(document).build()).toCompletableFuture()
    }

    @Introspected
    static record Item(String id) {
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("""
                type Query { blocking: String, async: String, reactive: String, items: [Item], formatted: String }
                type Item { id: ID, batched: String }
            """))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {

        final CountDownLatch started = new CountDownLatch(1)
        final CountDownLatch interrupted = new CountDownLatch(1)
        volatile CompletableFuture<String> future

        @Query
        String blocking() {
            return block()
        }

        @Query
        @Format("yyyy")
        LocalDate formatted() {
            block()
            return LocalDate.now()
        }

        @Query
        CompletableFuture<String> async() {
            future = new CompletableFuture<>()
            started.countDown()
            return future
        }

        @Query
        Mono<String> reactive() {
            return Mono.<String> never()
                    .doOnSubscribe { started.countDown() }
                    .doOnCancel { interrupted.countDown() }
        }

        @Query
        List<Item> items() {
            return [new Item("1")]
        }

        @Field
        @Batched
        List<String> batched(@Source List<Item> items) {
            block()
            return items.collect { it.id() }
        }

        private String block() {
            started.countDown()
            try {
                Thread.sleep(30_000)
                return "finished"
            } catch (InterruptedException e) {
                interrupted.countDown()
                throw e
            }
        }
    }
}
