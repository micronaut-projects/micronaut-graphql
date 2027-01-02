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
package example.observability;

import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.graphql.DataLoaderRegistrar;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.registries.ScheduledDataLoaderRegistry;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs the request scoped registry of the guide's observability section.
 */
@MicronautTest
@Property(name = "example.scheduled-registry", value = "true")
@Property(name = "example.batched", value = "false")
class RequestDataLoadersTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    Registries registries;

    @Inject
    BeanContext beanContext;

    @Test
    void eachRequestHasARegistryOfItsOwnThatIsClosedWhenTheRequestEnds() throws Exception {
        // without a registrar, such as that of batched resolvers, GraphQL uses the registry bean as it is
        assertTrue(beanContext.getBeansOfType(DataLoaderRegistrar.class).isEmpty());
        registries.created.clear();
        for (int i = 0; i < 2; i++) {
            Map<?, ?> response = client.toBlocking().retrieve(HttpRequest.POST("/graphql", Map.of("query", "{ books { title writer { name } } }")), Map.class);
            // only the scheduled registry has the authors data loader, and no resolver is batched
            assertEquals(Map.of("books", List.of(
                Map.of("title", "The Dispossessed", "writer", Map.of("name", "Ursula")),
                Map.of("title", "Excession", "writer", Map.of("name", "Iain")))), response.get("data"));
            assertNull(response.get("errors"));
        }

        List<ScheduledDataLoaderRegistry> created = List.copyOf(registries.created);
        assertEquals(2, created.size());
        assertNotSame(created.get(0), created.get(1));
        for (ScheduledDataLoaderRegistry registry : created) {
            assertTrue(isClosed(registry));
        }
    }

    private static boolean isClosed(ScheduledDataLoaderRegistry registry) throws ReflectiveOperationException {
        Field closed = ScheduledDataLoaderRegistry.class.getDeclaredField("closed");
        closed.setAccessible(true);
        return closed.getBoolean(registry);
    }

    @Singleton
    @Requires(property = "example.scheduled-registry", value = "true")
    static class Registries implements BeanCreatedEventListener<DataLoaderRegistry> {
        final List<ScheduledDataLoaderRegistry> created = new CopyOnWriteArrayList<>();

        @Override
        public DataLoaderRegistry onCreated(BeanCreatedEvent<DataLoaderRegistry> event) {
            if (event.getBean() instanceof ScheduledDataLoaderRegistry registry) {
                created.add(registry);
            }
            return event.getBean();
        }
    }
}
