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

import org.dataloader.BatchLoaderEnvironment
import org.dataloader.DataLoader
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderOptions
import org.dataloader.DataLoaderRegistry
import org.dataloader.instrumentation.ChainedDataLoaderInstrumentation
import org.dataloader.instrumentation.DataLoaderInstrumentation
import org.dataloader.instrumentation.DataLoaderInstrumentationContext
import spock.lang.Specification

import java.util.concurrent.CompletableFuture

class OperationDataLoaderInstrumentationSpec extends Specification {

    List<String> calls = []

    void "the instrumentations that began end, the last first, when another fails to begin"() {
        given:
        def chain = new OperationDataLoaderInstrumentation([recording("a"), recording("b"), failingToBegin()])

        when:
        chain.beginBatchLoader(Stub(DataLoader), [], BatchLoaderEnvironment.newBatchLoaderEnvironment().build())

        then:
        thrown(IllegalStateException)
        calls == ["begin a", "begin b", "dispatched b", "dispatched a"]
    }

    void "every instrumentation ends, the last first, when another fails to end"() {
        given:
        def chain = new OperationDataLoaderInstrumentation([recording("a"), failingToEnd(), recording("b")])
        def context = chain.beginBatchLoader(Stub(DataLoader), [], BatchLoaderEnvironment.newBatchLoaderEnvironment().build())

        when:
        context.onDispatched()

        then:
        thrown(IllegalStateException)
        calls == ["begin a", "begin b", "dispatched b", "dispatched a"]

        when:
        calls.clear()
        context.onCompleted([], null)

        then:
        thrown(IllegalStateException)
        calls == ["completed b", "completed a"]
    }

    void "a data loader built with the instrumentations of the request calls each once: #description"() {
        given:
        def a = recording("a")
        def b = recording("b")
        def other = recording("other")
        def chain = new OperationDataLoaderInstrumentation([a, b])
        def registry = DataLoaderRegistry.newRegistry().instrumentation(chain).build()
        DataLoader<String, String> loader = DataLoaderFactory.newDataLoader({ List<String> keys -> CompletableFuture.completedFuture(keys) } as org.dataloader.BatchLoader,
                DataLoaderOptions.newOptions().setInstrumentation(own(a, b, other)).build())

        when:
        registry.register("loader", OperationDataLoaderInstrumentation.withoutInstrumentationOf(loader, chain))
        DataLoader<String, String> registered = registry.getDataLoader("loader")
        def value = registered.load("k")
        registered.dispatch()

        then:
        value.join() == "k"
        calls.findAll { it.startsWith("begin") } == expected

        where:
        description                     | own                                                                     | expected
        "a chain of them"               | { x, y, z -> new ChainedDataLoaderInstrumentation([x, y]) }             | ["begin a", "begin b"]
        "one of them"                   | { x, y, z -> y }                                                        | ["begin a", "begin b"]
        "them and one of its own"       | { x, y, z -> new ChainedDataLoaderInstrumentation([x, z, y]) }          | ["begin a", "begin b", "begin other"]
        "one of its own"                | { x, y, z -> z }                                                        | ["begin a", "begin b", "begin other"]
    }

    private DataLoaderInstrumentation recording(String name) {
        return new DataLoaderInstrumentation() {
            @Override
            DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> dataLoader, List<?> keys, BatchLoaderEnvironment environment) {
                calls << "begin " + name
                return new DataLoaderInstrumentationContext<List<?>>() {
                    @Override
                    void onDispatched() {
                        calls << "dispatched " + name
                    }

                    @Override
                    void onCompleted(List<?> result, Throwable t) {
                        calls << "completed " + name
                    }
                }
            }
        }
    }

    private static DataLoaderInstrumentation failingToBegin() {
        return new DataLoaderInstrumentation() {
            @Override
            DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> dataLoader, List<?> keys, BatchLoaderEnvironment environment) {
                throw new IllegalStateException("begin")
            }
        }
    }

    private static DataLoaderInstrumentation failingToEnd() {
        return new DataLoaderInstrumentation() {
            @Override
            DataLoaderInstrumentationContext<List<?>> beginBatchLoader(DataLoader<?, ?> dataLoader, List<?> keys, BatchLoaderEnvironment environment) {
                return new DataLoaderInstrumentationContext<List<?>>() {
                    @Override
                    void onDispatched() {
                        throw new IllegalStateException("dispatched")
                    }

                    @Override
                    void onCompleted(List<?> result, Throwable t) {
                        throw new IllegalStateException("completed")
                    }
                }
            }
        }
    }
}
