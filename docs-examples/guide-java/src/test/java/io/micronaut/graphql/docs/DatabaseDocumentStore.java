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

// tag::imports[]
import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.persisted.PersistedDocumentStore;
import io.micronaut.scheduling.TaskExecutors;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
// end::imports[]

@Requires(property = "spec.name", value = "DatabaseDocumentStoreTest")
// tag::clazz[]
@Singleton
class DatabaseDocumentStore implements PersistedDocumentStore {

    private final DocumentRepository repository;
    private final ExecutorService blocking;

    DatabaseDocumentStore(DocumentRepository repository, @Named(TaskExecutors.BLOCKING) ExecutorService blocking) {
        this.repository = repository;
        this.blocking = blocking;
    }

    @Override
    public CompletionStage<@Nullable String> find(String id) {
        return CompletableFuture.supplyAsync(() -> repository.findBody(id).orElse(null), blocking);
    }
}
// end::clazz[]
