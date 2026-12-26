package app

import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.*

sealed interface Hit

@Introspected
data class Album(val name: String) : Hit

@Introspected
data class Book(val title: String) : Hit

@GraphQLApi
open class Api {
    @Query open fun search(): Hit? = null
}
