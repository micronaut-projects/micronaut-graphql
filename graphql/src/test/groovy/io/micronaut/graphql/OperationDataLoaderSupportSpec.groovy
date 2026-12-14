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
import io.micronaut.context.BeanContext
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry
import org.dataloader.instrumentation.DataLoaderInstrumentation
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

class OperationDataLoaderSupportSpec extends Specification {

    void "does not allocate a DataLoaderRegistry when no loaders or registrars exist even with DataLoaderInstrumentation beans"() {
        given:
        BeanContext beanContext = Mock(BeanContext)
        OperationDataLoaderSupport support = new OperationDataLoaderSupport(beanContext, null, [])
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput().query("{ hello }")

        when:
        support.configure(builder, GraphQLRequest.builder("{ hello }").build())

        then: "no DataLoaderRegistry bean exists and registrars are empty, so builder uses GraphQL Java default without extra allocation"
        builder.build().dataLoaderRegistry.getDataLoaders().isEmpty()
        0 * beanContext.getBeansOfType(DataLoaderInstrumentation)
    }

    void "instruments DataLoaderRegistry when registrars exist"() {
        given:
        DataLoaderInstrumentation instrumentation = Mock(DataLoaderInstrumentation)
        BeanContext beanContext = Stub(BeanContext) {
            getBeansOfType(DataLoaderInstrumentation) >> [instrumentation]
        }
        DataLoaderRegistrar registrar = { DataLoaderRegistry registry, GraphQLRequest req ->
            registry.register("items", DataLoaderFactory.newDataLoader { keys -> CompletableFuture.completedFuture(keys) })
        }
        OperationDataLoaderSupport support = new OperationDataLoaderSupport(beanContext, null, [registrar])
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput().query("{ hello }")

        when:
        support.configure(builder, GraphQLRequest.builder("{ hello }").build())
        DataLoaderRegistry registry = builder.build().dataLoaderRegistry
        registry.getDataLoader("items").load("a")
        registry.dispatchAll()

        then:
        1 * instrumentation.beginBatchLoader(_, ["a"], _)
    }
}
