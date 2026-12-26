package app

import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.*

@Introspected
data class Book(val title: String, val note: String?, val tags: List<String>)

@GraphQLApi
open class Api {
    @Query open fun book(title: String, note: String?, year: Int, pages: Int?): Book = TODO()
    @Query open fun maybeBook(like: Book, unlike: Book?): Book? = TODO()
    @Query open fun books(titles: List<String>): List<Book> = TODO()
    @Query open fun gaps(years: List<Int?>?): List<Book?> = TODO()
    @Query open fun shelves(): List<List<Book?>>? = TODO()
    @Query open fun unannotated(title: String?): List<Book?>? = TODO()
}
