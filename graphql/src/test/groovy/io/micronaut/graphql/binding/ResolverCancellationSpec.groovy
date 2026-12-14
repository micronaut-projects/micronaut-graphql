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

import graphql.GraphQL
import graphql.GraphQLContext
import graphql.schema.DataFetchingEnvironment
import graphql.schema.DataFetchingEnvironmentImpl
import graphql.schema.FieldCoordinates
import graphql.schema.GraphQLSchema
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeDefinitionRegistry
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.scheduling.annotation.ExecuteOn
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ResolverCancellationSpec extends Specification {

    static final String SPEC = "ResolverCancellationSpec"

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(["spec.name": SPEC])

    void "cancelling the stage of an offloaded resolver interrupts it: #field"() {
        given:
        Api api = context.getBean(Api)
        api.reset()

        when:
        CompletableFuture<?> stage = (CompletableFuture<?>) fetch(field)

        then:
        api.started.await(5, TimeUnit.SECONDS)

        when:
        stage.cancel(false)

        then:
        api.interrupted.await(5, TimeUnit.SECONDS)
        // offloaded, rather than run on the calling thread
        api.thread != Thread.currentThread().name

        where:
        field << ["blocking", "executingOn"]
    }

    private Object fetch(String field) {
        GraphQLSchema schema = context.getBean(GraphQL).graphQLSchema
        def definition = schema.queryType.getFieldDefinition(field)
        def fetcher = schema.codeRegistry.getDataFetcher(FieldCoordinates.coordinates("Query", field), definition)
        DataFetchingEnvironment environment = DataFetchingEnvironmentImpl.newDataFetchingEnvironment()
                .graphQLContext(GraphQLContext.newContext().build())
                .fieldDefinition(definition)
                .fieldType(definition.type)
                .build()
        return fetcher.get(environment)
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class Schema implements TypeDefinitionRegistryConfigurer {
        @Override
        void configure(TypeDefinitionRegistry registry) {
            registry.merge(new SchemaParser().parse("type Query { blocking: String, executingOn: String }"))
        }
    }

    @GraphQLApi
    @Requires(property = "spec.name", value = SPEC)
    static class Api {

        volatile CountDownLatch started
        volatile CountDownLatch interrupted
        volatile String thread

        void reset() {
            started = new CountDownLatch(1)
            interrupted = new CountDownLatch(1)
            thread = null
        }

        @Query
        String blocking() {
            return block()
        }

        @Query
        @ExecuteOn("io")
        String executingOn() {
            return block()
        }

        private String block() {
            thread = Thread.currentThread().name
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
