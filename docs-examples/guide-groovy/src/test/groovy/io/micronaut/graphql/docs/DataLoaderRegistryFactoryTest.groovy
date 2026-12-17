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
package io.micronaut.graphql.docs

import groovy.transform.CompileStatic
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Requires
import io.micronaut.context.event.BeanCreatedEvent
import io.micronaut.context.event.BeanCreatedEventListener
import io.micronaut.context.event.BeanPreDestroyEvent
import io.micronaut.context.event.BeanPreDestroyEventListener
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.spock.annotation.MicronautTest
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.dataloader.registries.ScheduledDataLoaderRegistry
import spock.lang.Specification

import java.util.concurrent.atomic.AtomicInteger

@MicronautTest
@Property(name = "spec.name", value = "DataLoaderRegistryFactoryTest")
class DataLoaderRegistryFactoryTest extends Specification {

    @Inject
    GraphQLTester tester

    @Inject
    Registries registries

    void "each operation has a registry of its own closed when it ends"() {
        given:
        int created = registries.created.get()
        int closed = registries.closed.get()

        when:
        2.times {
            tester.document("{ books { title author { name } } }")
                .execute()
                .path("books[0].author.name").entity(String).isEqualTo("Iain M. Banks")
        }

        then:
        registries.created.get() == created + 2
        registries.closed.get() == closed + 2
    }

    @Singleton
    @Requires(property = "spec.name", value = "DataLoaderRegistryFactoryTest")
    @CompileStatic
    static class Registries implements BeanCreatedEventListener<ScheduledDataLoaderRegistry>,
            BeanPreDestroyEventListener<ScheduledDataLoaderRegistry> {

        final AtomicInteger created = new AtomicInteger()
        final AtomicInteger closed = new AtomicInteger()

        @Override
        ScheduledDataLoaderRegistry onCreated(BeanCreatedEvent<ScheduledDataLoaderRegistry> event) {
            created.incrementAndGet()
            event.bean
        }

        @Override
        ScheduledDataLoaderRegistry onPreDestroy(BeanPreDestroyEvent<ScheduledDataLoaderRegistry> event) {
            closed.incrementAndGet()
            event.bean
        }
    }
}
