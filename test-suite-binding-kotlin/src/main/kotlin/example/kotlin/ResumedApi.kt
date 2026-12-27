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
package example.kotlin

import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.annotation.Subscription
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.runtime.http.scope.RequestScope
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import reactor.core.publisher.Flux

/**
 * Tells who sent the request that the bean was created for, and the path of the current request.
 */
@RequestScope
open class Caller {

    private val name = ServerRequestContext.currentRequest<Any>().map { it.headers["X-Caller"] }.orElse("nobody")

    open fun describe(): String =
        "$name at " + ServerRequestContext.currentRequest<Any>().map { it.path }.orElse("no request")
}

/**
 * Suspend functions that read the request once a thread that does not have it has resumed them.
 */
@GraphQLApi
open class ResumedApi(private val caller: Caller) {

    @Query
    open suspend fun resumedValue(): String {
        delay(10)
        return caller.describe()
    }

    @Query
    open suspend fun resumedFlow(): Flow<String> {
        delay(10)
        return callerFlow()
    }

    @Query
    open suspend fun resumedFlux(): Flux<String> {
        delay(10)
        return callerFlux()
    }

    /**
     * The threads that the function starts and resumes on.
     */
    @Query
    @ExecuteOn(TaskExecutors.IO)
    open suspend fun executorThreads(): List<String> {
        val started = Thread.currentThread().name
        delay(10)
        return listOf(started, Thread.currentThread().name)
    }

    /**
     * The thread that calls the function, and the one that it switches to at once.
     */
    @Query
    open suspend fun switchedThreads(): List<String> =
        listOf(Thread.currentThread().name, withContext(Dispatchers.Default) { Thread.currentThread().name })

    @Field
    @Batched
    open suspend fun resumedNote(@Source books: List<Book>): Map<Book, String> {
        delay(10)
        return books.associateWith { "${it.title}: ${caller.describe()}" }
    }

    @Field
    @Batched
    open suspend fun resumedFlowNote(@Source books: List<Book>): Flow<String> {
        delay(10)
        return flow { books.forEach { emit("${it.title}: ${caller.describe()}") } }
    }

    @Field
    @Batched
    open suspend fun resumedFluxNote(@Source books: List<Book>): Flux<String> {
        delay(10)
        return Flux.fromIterable(books).map { "${it.title}: ${caller.describe()}" }
    }

    @Subscription
    open suspend fun resumedFlowEvents(): Flow<String> {
        delay(10)
        return callerFlow()
    }

    @Subscription
    open suspend fun resumedFluxEvents(): Flux<String> {
        delay(10)
        return callerFlux()
    }

    private fun callerFlow(): Flow<String> = flow {
        emit(caller.describe())
        delay(10)
        emit(caller.describe())
    }

    private fun callerFlux(): Flux<String> = Flux.defer { Flux.just(caller.describe()) }
}
