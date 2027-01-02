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

import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * The fields the examples of the page on moving from Micronaut GraphQL Tools use.
 */
@GraphQLApi
public class MigrationApi {

    @Query
    public String shout() {
        return "hello";
    }

    @Query
    public String shoutBeforeMoving() {
        return "hello";
    }

    // tag::before[]
    @Query
    public CompletionStage<String> resolverThread() {
        return CompletableFuture.completedFuture(Thread.currentThread().getName()); // <1>
    }
    // end::before[]

    // tag::after[]
    @Query
    @ExecuteOn(TaskExecutors.BLOCKING) // <1>
    public CompletionStage<String> blockingResolverThread() {
        return CompletableFuture.completedFuture(Thread.currentThread().getName());
    }
    // end::after[]
}
