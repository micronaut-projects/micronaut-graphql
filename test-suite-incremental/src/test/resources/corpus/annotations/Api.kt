package app

import io.micronaut.core.annotation.Introspected
import io.micronaut.core.bind.annotation.Bindable
import io.micronaut.graphql.annotation.*

@GraphQLName("Kind")
enum class Genre { @GraphQLName("NOVEL") FICTION, HISTORY, @GraphQLDeprecated("Use HISTORY") PAST }

@Introspected
@GraphQLName(value = "Volume", input = "VolumeData")
data class Book(@GraphQLName("name") @GraphQLDescription("The name") val title: String,
                @GraphQLIgnore(input = false) val written: String?,
                @GraphQLIgnore(output = false) val read: String?,
                @GraphQLDeprecated("Use name") val label: String?)

@Introspected
data class Filter(@Bindable(defaultValue = "10") val limit: Int, @Bindable(defaultValue = "FICTION") val genre: Genre?)

@GraphQLApi
open class Api {
    @Query("volumes") @GraphQLDescription("Counts the volumes")
    open fun count(@Argument(value = "max", defaultValue = "10") limit: Int,
                   @Argument(defaultValue = "NOVEL") genre: Genre,
                   @GraphQLDeprecated("Use genre") filter: Filter?): Int = 1

    @Mutation @GraphQLDeprecated("Use another")
    open fun save(book: Book?): Book? = null
}
