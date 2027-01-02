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

// tag::imports[]
import groovy.transform.CompileStatic
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.DataLoaderRegistrar
import io.micronaut.graphql.GraphQLRequest
import jakarta.inject.Singleton
import org.dataloader.DataLoaderFactory
import org.dataloader.DataLoaderRegistry

import java.util.concurrent.CompletableFuture
// end::imports[]

@Requires(property = "spec.name", value = "AuthorDataLoaderRegistrarTest")
// tag::clazz[]
@Singleton
@CompileStatic
class AuthorDataLoaderRegistrar implements DataLoaderRegistrar {

    private static final Map<String, Author> AUTHORS = [
            banks : new Author("banks", "Iain M. Banks"),
            leckie: new Author("leckie", "Ann Leckie")].asImmutable()

    @Override
    void registerDataLoaders(DataLoaderRegistry registry, GraphQLRequest request) {
        registry.register("authorById", DataLoaderFactory.<String, Author>newDataLoader { List<String> ids ->
            CompletableFuture.completedFuture(ids.collect { AUTHORS[it] })
        })
    }
}
// end::clazz[]
