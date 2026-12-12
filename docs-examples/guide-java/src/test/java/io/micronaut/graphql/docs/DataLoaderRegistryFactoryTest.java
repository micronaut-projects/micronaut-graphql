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
package io.micronaut.graphql.docs;

import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.event.BeanPreDestroyEvent;
import io.micronaut.context.event.BeanPreDestroyEventListener;
import io.micronaut.graphql.test.GraphQLTester;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.dataloader.registries.ScheduledDataLoaderRegistry;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

@MicronautTest
@Property(name = "spec.name", value = "DataLoaderRegistryFactoryTest")
class DataLoaderRegistryFactoryTest {

    @Inject
    GraphQLTester tester;

    @Inject
    Registries registries;

    @Test
    void eachOperationHasARegistryOfItsOwnClosedWhenItEnds() {
        int created = registries.created.get();
        int closed = registries.closed.get();

        for (int i = 0; i < 2; i++) {
            tester.document("{ books { title author { name } } }")
                .execute()
                .path("books[0].author.name").entity(String.class).isEqualTo("Iain M. Banks");
        }

        assertEquals(created + 2, registries.created.get());
        assertEquals(closed + 2, registries.closed.get());
    }

    @Singleton
    @Requires(property = "spec.name", value = "DataLoaderRegistryFactoryTest")
    static class Registries implements BeanCreatedEventListener<ScheduledDataLoaderRegistry>,
            BeanPreDestroyEventListener<ScheduledDataLoaderRegistry> {

        final AtomicInteger created = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();

        @Override
        public ScheduledDataLoaderRegistry onCreated(BeanCreatedEvent<ScheduledDataLoaderRegistry> event) {
            created.incrementAndGet();
            return event.getBean();
        }

        @Override
        public ScheduledDataLoaderRegistry onPreDestroy(BeanPreDestroyEvent<ScheduledDataLoaderRegistry> event) {
            closed.incrementAndGet();
            return event.getBean();
        }
    }
}
