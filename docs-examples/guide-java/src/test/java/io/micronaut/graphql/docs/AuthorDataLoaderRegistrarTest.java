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
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderRegistry;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;

@MicronautTest
@Property(name = "spec.name", value = "AuthorDataLoaderRegistrarTest")
class AuthorDataLoaderRegistrarTest {

    @Inject
    AuthorDataLoaderRegistrar registrar;

    @Test
    void loadsAuthorsFromRegistrar() {
        DataLoaderRegistry registry = new DataLoaderRegistry();
        registrar.registerDataLoaders(registry, GraphQLRequest.builder("{}").build());
        DataLoader<String, Author> loader = registry.getDataLoader("authorById");
        CompletableFuture<Author> future = loader.load("banks");
        registry.dispatchAllWithCount();
        assertEquals("Iain M. Banks", future.join().name());
    }
}
