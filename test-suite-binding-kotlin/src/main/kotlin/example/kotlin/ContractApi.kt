package example.kotlin

import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.Argument
import io.micronaut.graphql.annotation.Batched
import io.micronaut.graphql.annotation.ContextValue
import io.micronaut.graphql.annotation.Field
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.annotation.Source

@Introspected
data class Volume(val id: String, val title: String)

interface VolumeByIdContract<T> {
    @Query
    fun volume(id: String): T?
}

interface VolumeNumberContract<N> {
    @Query
    fun volumeNumber(@Argument("number") number: N): Int
}

// kapt writes List<? extends T> here, and List<String> in a class that gives T a final type
interface VolumeListContract<T> {
    @Query
    fun volumeList(@Argument("ids") ids: List<T>): String

    @Query
    fun volumeSet(@Argument("ids") ids: Set<T>): String

    @Query
    suspend fun volumeNested(@Argument("ids") ids: List<List<T?>>): String

    @Query
    fun volumeLabels(@ContextValue("labels") labels: Map<String, T>?): String
}

open class Shelf

interface ShelfContract<T : Shelf> {
    @Query
    fun volumeShelves(@ContextValue("shelves") shelves: List<T>?): String
}

@GraphQLApi
class VolumeListApi : VolumeListContract<String>, ShelfContract<Shelf> {
    override fun volumeList(ids: List<String>): String = ids.joinToString()

    // an overload, which takes nothing
    fun volumeList(ids: Int): String = volumeList(listOf("$ids"))

    override fun volumeSet(ids: Set<String>): String = ids.joinToString()

    override suspend fun volumeNested(ids: List<List<String?>>): String = ids.flatten().joinToString()

    override fun volumeLabels(labels: Map<String, String>?): String = "labels=$labels"

    override fun volumeShelves(shelves: List<Shelf>?): String = "shelves=$shelves"
}

interface VolumeContract {
    @Query
    fun volumes(@Argument("first") limit: Int?): List<Volume>

    @Query
    fun volumeDefault(): String = "default"

    @Query
    suspend fun volumeSuspend(@Argument("name") other: String): String

    @Query
    fun volumeTenant(@ContextValue("tenant") tenant: String?): String

    @Field
    fun shout(@Source volume: Volume, upper: Boolean?): String

    @Field
    @Batched
    fun batchedTitle(@Source volumes: List<Volume>): List<String>

    @Mutation
    fun addVolume(title: String): Volume
}

interface VolumeCountContract {
    @Query
    fun volumeCount(): Int
}

abstract class VolumeCountBase : VolumeCountContract {
    override fun volumeCount(): Int = 1
}

@GraphQLApi
class VolumeApi : VolumeContract, VolumeByIdContract<Volume> {
    override fun volume(id: String): Volume = Volume(id, "byId")

    override fun volumes(limit: Int?): List<Volume> = listOf(Volume("1", "limit=$limit"))

    override suspend fun volumeSuspend(other: String): String = "suspend $other"

    override fun volumeTenant(tenant: String?): String = "tenant=$tenant"

    override fun shout(volume: Volume, upper: Boolean?): String = "${volume.title}:$upper"

    override fun batchedTitle(volumes: List<Volume>): List<String> = volumes.map { "batched ${it.title}" }

    override fun addVolume(title: String): Volume = Volume("2", title)
}

// repeats the annotations, as kapt does not see that a method with a primitive for a type argument implements the contract
@GraphQLApi
class VolumeNumberApi : VolumeNumberContract<Int> {
    @Query
    override fun volumeNumber(@Argument("number") number: Int): Int = number
}

@GraphQLApi
class VolumeCountApi : VolumeCountBase()

@GraphQLApi
open class VolumeAgeApi {
    @Query("volumeAge")
    open fun age(@Argument("years") number: Int): Int = number
}

// its own annotation decides alone: a second field, whose argument has the name of the parameter
@GraphQLApi
class VolumeNextAgeApi : VolumeAgeApi() {
    @Query("volumeNextAge")
    override fun age(number: Int): Int = number + 1
}

interface VolumePlaceContract {
    @Query
    fun volumePlace(): String = "shelf"
}

@GraphQLApi
open class VolumePlaceApi : VolumePlaceContract

// takes nothing, as the superclass is a bean that has the method
@GraphQLApi
class VolumeOtherPlaceApi : VolumePlaceApi() {
    override fun volumePlace(): String = "other"
}
