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

import io.micronaut.core.annotation.Introspected
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.graphql.InputValue
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.core.convert.format.Format
import io.micronaut.graphql.annotation.GraphQLFormatLocale
import io.micronaut.graphql.annotation.GraphQLId
import io.micronaut.graphql.annotation.GraphQLName
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source
import io.micronaut.graphql.annotation.Subscription
import io.micronaut.http.context.ServerRequestContext
import io.micronaut.runtime.Micronaut
import jakarta.validation.Valid
import jakarta.validation.constraints.Min
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.math.BigDecimal
import java.util.Optional
import java.util.concurrent.CountDownLatch

fun main(args: Array<String>) {
    Micronaut.run(*args)
}

@Introspected
data class Book(val title: String, val subtitle: String?)

@Introspected
data class SearchFilter(val query: String = "all", @field:Min(1) val limit: Int? = 10)

@Introspected
data class TaggedItem(@GraphQLId val id: String, @GraphQLName("label") val title: String)

@Introspected
data class Price(@Format("#,##0.00") @GraphQLFormatLocale("de") val amount: BigDecimal)

@Introspected
data class ShelfFilter(val prefix: String, val suffix: String? = " (default)", val limit: Int? = 10, val unit: String = "x")

/**
 * Properties that cannot be null, and that the schema gives a default value.
 */
@Introspected
data class StampInput(val text: String, val note: InputValue<String>) {
    var ink: String = "none"
}

/**
 * An enum that the module uses only as the type argument of a class of its own.
 */
enum class Mark {
    @GraphQLName("READ")
    DONE,
    UNREAD
}

@Introspected
data class Marked<T>(val mark: T?, val others: List<T>? = null)

/**
 * An enum that the module uses only as the element of a list.
 */
enum class Shade {
    @GraphQLName("LIGHT")
    PALE,
    DARK
}

/**
 * An enum that the module uses only in an open class.
 */
enum class DraftState {
    @GraphQLName("OPEN")
    EDITABLE,
    CLOSED
}

@Introspected
open class Draft(val state: DraftState?)

enum class Order {
    @GraphQLName("NEWEST")
    LATEST,
    OLDEST
}

/**
 * The default value names the constant of an enum that is a type argument.
 */
@Introspected
data class Sorting(@param:Bindable(defaultValue = "LATEST") val first: Optional<Order>, val then: Order?)

@GraphQLApi
open class KotlinApi {

    @Query
    open suspend fun greeting(name: String): String {
        delay(10)
        return "Hello $name"
    }

    /**
     * Resumes on a thread of another dispatcher, and greets with the path of the request that the
     * context propagated there.
     */
    @Query
    open suspend fun dispatchedGreeting(name: String): String = withContext(Dispatchers.Default) {
        delay(10)
        val path = ServerRequestContext.currentRequest<Any>().map { it.path }.orElse("no request")
        "Hello $name from $path"
    }

    @Query
    open fun deferredGreeting(name: String): Deferred<String> = CompletableDeferred("Deferred $name")

    @Query
    open fun lazyGreeting(name: String): Deferred<String> =
        CoroutineScope(Dispatchers.Default).async(start = CoroutineStart.LAZY) { "Lazy $name" }

    @Query
    open fun filtered(filter: ShelfFilter): String = "${filter.prefix}${filter.suffix ?: " (null)"} ${filter.unit}${filter.limit}"

    @Query
    open fun price(): Price = Price(BigDecimal("1234.5"))

    @Query
    open fun stamped(stamp: StampInput, place: String): String = "${stamp.text} in ${stamp.ink} at $place" + if (stamp.note.isOmitted) "" else ", note ${stamp.note.get()}"

    @Query
    open fun opposite(marked: Marked<Mark>): Marked<Mark> =
        Marked(opposite(marked.mark), marked.others?.map(::opposite))

    private fun opposite(mark: Mark?): Mark = if (mark == Mark.DONE) Mark.UNREAD else Mark.DONE

    @Query
    open fun reversed(shades: List<Shade>): List<Shade> = shades.map { if (it == Shade.PALE) Shade.DARK else Shade.PALE }

    /**
     * The lists are of wildcards in Java: the class is open, and the result is that of a continuation.
     */
    @Query
    open suspend fun toggled(drafts: List<Draft>): List<Draft> {
        delay(1)
        return drafts.map { Draft(if (it.state == DraftState.EDITABLE) DraftState.CLOSED else DraftState.EDITABLE) }
    }

    @Query
    open fun ordered(by: Sorting): Order = by.first.orElseGet { by.then ?: Order.OLDEST }

    @Query
    open fun shelf(): List<Book> = listOf(Book("Dune", null), Book("Dune Messiah", "Book two"))

    @Query
    open suspend fun search(@Valid filter: SearchFilter): TaggedItem {
        delay(1)
        return TaggedItem("item-1", "${filter.query}:${filter.limit}")
    }

    /**
     * Counts down [started] when it runs and [cancelled] when its coroutine is cancelled.
     */
    @Query
    open suspend fun slowGreeting(): String {
        started.countDown()
        try {
            delay(30_000)
            return "Too late"
        } catch (e: kotlinx.coroutines.CancellationException) {
            cancelled.countDown()
            throw e
        }
    }

    /**
     * Gives a value that others share.
     */
    @Query
    open fun sharedGreeting(): Deferred<String> = shared

    @Field
    open suspend fun blurb(@Source book: Book): String {
        delay(1)
        return "${book.title} is a classic"
    }

    @Field
    @Batched
    open suspend fun note(@Source books: List<Book>): Map<Book, String> {
        delay(1)
        return books.associateWith { "${it.title} note" }
    }

    @Field
    @Batched
    open fun tagline(@Source books: List<Book>): Deferred<Map<Book, String>> =
        CompletableDeferred(books.associateWith { "${it.title} tagline" })

    @Mutation
    open fun shout(text: String): String = text.uppercase()

    @Subscription
    open fun ticks(count: Int): Flow<Int> = flow {
        for (i in 1..count) {
            emit(i)
        }
    }

    @Subscription
    open suspend fun suspendTicks(count: Int): Flow<Int> {
        delay(1)
        return ticks(count)
    }

    companion object {
        @Volatile
        var shared = CompletableDeferred<String>()

        @Volatile
        var started = CountDownLatch(1)

        @Volatile
        var cancelled = CountDownLatch(1)
    }
}
