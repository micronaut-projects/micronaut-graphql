package app

import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.*

@Introspected
abstract class Item {
    @GraphQLId lateinit var id: String
}

@Introspected
class Book : Item() {
    var active: Boolean = false
    var aName: String = ""
    var URL: String? = null
}

@Introspected
data class Values(val isOpen: Boolean, val isSold: Boolean?, val b: Byte, val s: Short, val l: Long, val f: Float,
                  val c: Char, val uuid: java.util.UUID)

@GraphQLApi
open class Api {
    @Query open fun book(input: Book?): Book? = null
    @Query open fun values(input: Values?): Values? = null
}
