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
import org.dataloader.BatchLoader
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderOptions
import org.dataloader.DataLoaderRegistry
import org.dataloader.DelegatingDataLoader
import org.dataloader.instrumentation.ChainedDataLoaderInstrumentation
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

    void "the data loader that registerAndGet returns is the one that the request dispatches: #count instrumentations, #own of its own"() {
        given:
        List<DataLoaderInstrumentation> beans = (0..<count).collect { new DataLoaderInstrumentation() { } }
        BeanContext beanContext = Stub(BeanContext) {
            getBeansOfType(DataLoaderInstrumentation) >> beans
        }
        DataLoaderOptions.Builder options = DataLoaderOptions.newOptions()
        if (own != "none") {
            options.setInstrumentation(new ChainedDataLoaderInstrumentation((own == "one" ? [] : beans) + [new DataLoaderInstrumentation() { }]))
        }
        List<List<String>> batches = []
        DataLoader<String, String> kept = null
        DataLoaderRegistrar registrar = { DataLoaderRegistry registry, GraphQLRequest req ->
            kept = registry.registerAndGet("names", DataLoaderFactory.newDataLoader({ List<String> keys -> batches << keys; CompletableFuture.completedFuture(keys) } as BatchLoader, options.build()))
            kept.prime("primed", "before")
        }

        when:
        DataLoaderRegistry registry = registry(beanContext, registrar)
        CompletableFuture<String> loaded = kept.load("key")
        CompletableFuture<String> primed = kept.load("primed")
        registry.dispatchAll()

        then:
        loaded.getNow(null) == "key"
        primed.getNow(null) == "before"
        batches == [["key"]]

        where:
        [count, own] << [[0, 1, 2], ["none", "one", "one and those of the request"]].combinations()
    }

    void "a DelegatingDataLoader around a data loader with the name and the instrumentation of the registry is registered itself: #count instrumentations"() {
        given:
        BeanContext beanContext = Stub(BeanContext) {
            getBeansOfType(DataLoaderInstrumentation) >> (0..<count).collect { new DataLoaderInstrumentation() { } }
        }
        DataLoader<String, String> delegating = null
        DataLoaderRegistrar registrar = { DataLoaderRegistry registry, GraphQLRequest req ->
            DataLoaderOptions.Builder options = DataLoaderOptions.newOptions()
            if (registry.instrumentation != null) {
                options.setInstrumentation(registry.instrumentation)
            }
            delegating = new UpperCaseDataLoader(DataLoaderFactory.newDataLoader("names", { List<String> keys -> CompletableFuture.completedFuture(keys) } as BatchLoader, options.build()))
            registry.register("names", delegating)
        }

        when:
        DataLoaderRegistry registry = registry(beanContext, registrar)
        CompletableFuture<String> loaded = registry.getDataLoader("names").load("key")
        registry.dispatchAll()

        then:
        registry.getDataLoader("names").is(delegating)
        loaded.getNow(null) == "KEY"

        where:
        count << [0, 1, 2]
    }

    private static DataLoaderRegistry registry(BeanContext beanContext, DataLoaderRegistrar registrar) {
        ExecutionInput.Builder builder = ExecutionInput.newExecutionInput().query("{ hello }")
        new OperationDataLoaderSupport(beanContext, null, [registrar]).configure(builder, GraphQLRequest.builder("{ hello }").build())
        builder.build().dataLoaderRegistry
    }

    static class UpperCaseDataLoader extends DelegatingDataLoader<String, String> {
        UpperCaseDataLoader(DataLoader<String, String> delegate) {
            super(delegate)
        }

        @Override
        CompletableFuture<String> load(String key, Object context) {
            super.load(key.toUpperCase(), context)
        }

        @Override
        CompletableFuture<String> load(String key) {
            super.load(key.toUpperCase())
        }
    }
}
