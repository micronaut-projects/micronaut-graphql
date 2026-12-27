package app

import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.*
import io.micronaut.graphql.pagination.Connection
import kotlinx.coroutines.flow.Flow
import java.util.Optional

@Introspected
data class Book(val title: String)

@Introspected
data class Box<T : Any>(val value: T, val other: T?, val values: List<T>)

abstract class Crud<T : Any> {
    @Query open fun find(title: String): T? = null
    @Mutation open fun save(input: T): T = input
}

@GraphQLApi
open class Api : Crud<Book>() {
    @Query open fun box(): Box<Book> = TODO()
    @Query open fun page(first: Int?): Connection<Book> = TODO()
    @Query open fun optional(title: Optional<String>): Optional<Book> = TODO()
    @Query open suspend fun later(): Book = TODO()
    @Query open suspend fun maybeLater(): Book? = TODO()
    @Subscription open fun added(): Flow<Book> = TODO()
}
