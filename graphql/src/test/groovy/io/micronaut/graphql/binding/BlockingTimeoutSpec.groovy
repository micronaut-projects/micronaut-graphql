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
import io.micronaut.graphql.GraphQLErrorType
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Specification

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A request that times out while its resolver holds the only worker of the blocking executor,
 * which also completes the requests that time out.
 */
class BlockingTimeoutSpec extends Specification {

    static final String SPEC = "BlockingTimeoutSpec"

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run([
            "spec.name"                                 : SPEC,
            "graphql.execution.timeout"                 : "300ms",
            "micronaut.executors.blocking.type"         : "fixed",
            "micronaut.executors.blocking.number-of-threads": 1,
            "micronaut.executors.blocking.virtual"      : false])

    void "a resolver that holds the only worker of the blocking executor is interrupted when its request times out, which is answered"() {
        given:
        Api api = context.getBean(Api)

        when:
        ExecutionResult result = context.getBean(GraphQLExecutor).execute(GraphQLRequest.builder("{ waiting }").build())
                .toCompletableFuture().get(10, TimeUnit.SECONDS)

        then:
        api.started.await(0, TimeUnit.SECONDS)
        result.errors[0].errorType == GraphQLErrorType.TIMEOUT
        api.interrupted.await(5, TimeUnit.SECONDS)
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("type Query { waiting: String }"))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {

        final CountDownLatch started = new CountDownLatch(1)
        final CountDownLatch interrupted = new CountDownLatch(1)

        @Query
        String waiting() {
            started.countDown()
            try {
                // until the request is stopped
                Thread.sleep(60_000)
                return "finished"
            } catch (InterruptedException e) {
                interrupted.countDown()
                throw e
            }
        }
    }
}
