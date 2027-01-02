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

import graphql.schema.DataFetchingEnvironment
import io.micronaut.core.annotation.AccessorsStyle
import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.annotation.ReflectiveAccess
import io.micronaut.graphql.annotation.GraphQLName
import jakarta.annotation.security.PermitAll
import jakarta.annotation.security.RolesAllowed

// Types whose content only an administrator may read, each with the annotation somewhere else. Everyone
// may read their labels.

/**
 * An access annotation that can be given more than once.
 */
@Repeatable
@RolesAllowed("ADMIN")
annotation class Needs(val value: String)

@JvmInline
value class Code(val value: String)

@JvmInline
value class OptionalCode(val value: String?)

// a creator, which an introspection describes rather than the constructor with the annotation

@Introspected
class Parcel private constructor(val label: String, @param:OnlyAdmins val content: String) {
    companion object {
        @Creator
        fun of(label: String, code: String) = Parcel(label, code)
    }
}

@Introspected
class Packet(val label: String, @param:OnlyAdmins val content: String) {
    companion object {
        @Creator
        @JvmStatic
        fun of(label: String, code: String) = Packet(label, code)
    }
}

@Introspected(constructors = true)
class Pouch @Creator constructor(val label: String, @param:OnlyAdmins val content: String) {
    companion object {
        @Creator
        fun of(label: String, @OnlyAdmins code: String) = Pouch(label, code)
    }
}

// a creator whose parameter is of a value class: KSP takes it for the type that the class wraps

@Introspected(annotationMetadata = false)
class Envelope(val label: String, @param:OnlyAdmins val content: String?) {
    companion object {
        @Creator
        fun of(label: String, @OnlyAdmins code: OptionalCode?) = Envelope(label, code?.value)
    }
}

@Introspected(annotationMetadata = false)
class Folder(val label: String, @param:OnlyAdmins val content: Array<String>) {
    companion object {
        @Creator
        fun of(label: String, @OnlyAdmins codes: Array<Code>) = Folder(label, codes.map { it.value }.toTypedArray())
    }
}

abstract class Sealing<P> {
    @Creator
    open fun of(label: String, @OnlyAdmins code: P): Letter = Letter(label, code.toString())
}

@Introspected(annotationMetadata = false)
class Letter(val label: String, @param:OnlyAdmins val content: String) {
    companion object : Sealing<Code>()
}

abstract class Filing<P> {
    @Creator
    open fun of(label: String, @OnlyAdmins codes: P): Binder = Binder(label, arrayOf(codes.toString()))
}

@Introspected(annotationMetadata = false)
class Binder(val label: String, @param:OnlyAdmins val content: Array<String>) {
    companion object : Filing<Array<Code>>()
}

@Introspected(annotationMetadata = false)
class Scale(val label: String, @param:OnlyAdmins val content: Comparable<*>) {
    companion object {
        @Creator
        fun <T> of(label: String, @OnlyAdmins code: T) where T : Comparable<T>, T : Number = Scale(label, code)
    }
}

// a constructor that Kotlin hides, and gives the annotation to another one that it adds

@Introspected
class Capsule(val code: Code, val label: String, @param:OnlyAdmins val content: String)

sealed class Container(val label: String, @param:OnlyAdmins val content: String)

@Introspected
class Barrel(label: String, content: String) : Container(label, content)

class Warehouse {
    @Introspected
    inner class Shelf(val label: String, @param:OnlyAdmins val content: String)
}

@Introspected
enum class Compartment(val label: String, @param:OnlyAdmins val content: String) {
    LEFT("left", "gold")
}

// the property itself, whose annotations Kotlin gives to a method that it adds

class Bag(val label: String) {
    @OnlyAdmins
    val content: String = "gold"
}

@Introspected
class Basket(val label: String) {
    @OnlyAdmins
    val content: String = "gold"
}

@Introspected
class Bucket(val label: String, @property:OnlyAdmins val content: String)

@Introspected
class Bin(val label: String) {
    @OnlyAdmins
    @JvmField
    val content: String = "gold"
}

interface Contained {
    @OnlyAdmins
    val content: String
}

@ReflectiveAccess
class Box(val label: String, override val content: String) : Contained

@Introspected
class Carton(val label: String, override val content: String) : Contained

abstract class Keeping {
    @OnlyAdmins
    protected abstract val content: String
}

@Introspected
class Safe(val label: String, public override val content: String) : Keeping()

// a getter that Kotlin names otherwise, so that the field is read

class Vial(val label: String, @get:OnlyAdmins val content: Code)

@Introspected
class Flask(val label: String, @get:OnlyAdmins internal val content: String)

abstract class Preserving {
    @get:OnlyAdmins
    internal abstract val content: String
}

@Introspected
class Tin(val label: String, @get:GraphQLName("body") override val content: String) : Preserving()

@Introspected
class Can(val label: String, @param:OnlyAdmins @get:GraphQLName("body") internal val content: String)

@Introspected
class Pan(val label: String) {
    @OnlyAdmins
    @get:GraphQLName("body")
    internal val content: String = "gold"
}

class Flagon(val label: String) {
    @OnlyAdmins
    @get:JvmName("fetchContent")
    val content: String = "gold"
}

@Introspected
class Pitcher(val label: String) {
    @get:OnlyAdmins
    @get:JvmName("fetchContent")
    val content: String = "gold"
}

// the field of a delegate, which Kotlin names otherwise

class Cask(val label: String) {
    @delegate:OnlyAdmins
    val content: String by lazy { "gold" }
}

// a method that is no getter, beside a field that has none

class Crock(@JvmField val label: String, private val content: String) {
    @OnlyAdmins
    fun describe(): String = content

    fun isLabelled(label: String) = this.label == label
}

class Jug(val label: String, private val content: String) {
    @OnlyAdmins
    fun describe(): String = content
}

// a restricted getter, beside a field that has none

class Keg(private val label: String, @get:OnlyAdmins val content: String)

// a getter that takes the environment of the field

class Drawer(val label: String) {
    @OnlyAdmins
    fun getContent(environment: DataFetchingEnvironment) = "gold"
}

// an annotation given twice, which is in a container

class Jar(val label: String, @get:Needs("a") @get:Needs("b") val content: String)

@Introspected
open class Pot(val label: String, @param:Needs("a") @param:Needs("b") val content: String)

// a property whose getter also is that of one with another name

@Introspected
class Switch(val label: String, @param:OnlyAdmins val isContent: Boolean)

@Introspected
class Lamp(val label: String, @field:OnlyAdmins val isContent: Boolean)

// a getter with the name of a method that reads another property

class Hamper(val label: String) {
    @get:OnlyAdmins
    @get:JvmName("label")
    val content: String = "gold"
}

// a field that others may set, whose getter Kotlin names otherwise

class Hatbox(val label: String) {
    @get:OnlyAdmins
    @get:JvmName("fetchContent")
    lateinit var content: String
}

// a getter with the name of that of another property, which has none

class Pannier(private val count: Int) {
    @get:OnlyAdmins
    @get:JvmName("getCount")
    val content: String = "gold"

    fun isEmpty() = count == 0
}

// a field that others may set and that has no getter

class Creel(@JvmField var label: String) {
    @OnlyAdmins
    fun describe(): String = "gold"

    fun isLabelled(label: String) = this.label == label
}

// a getter that Kotlin names otherwise, beside a method of the name of the property that nothing reads

class Hutch(val label: String) {
    @get:OnlyAdmins
    @get:JvmName("fetchContent")
    val content: String = "gold"

    fun length() = content().length

    private fun content(): String = "straw"
}

// a property of the companion object, whose field is in the class

class Larder(val label: String) {
    companion object {
        @OnlyAdmins
        val content: String = "gold"
    }
}

class Scullery(val label: String) {
    companion object {
        @get:OnlyAdmins
        @get:JvmName("fetchContent")
        val content: String = "gold"
    }
}

class Loft(val label: String) {
    companion object {
        @JvmStatic
        @OnlyAdmins
        val content: String
            get() = "gold"
    }
}

class Attic(val label: String) {
    @OnlyAdmins
    companion object {
        val content: String = "gold"
    }
}

class Cellar(val label: String) {
    fun length() = content.length

    private companion object Stock {
        @OnlyAdmins
        private val content: String = "gold"
    }
}

interface Stocked {
    companion object {
        @OnlyAdmins
        const val content: String = "gold"
    }
}

@ReflectiveAccess
class Pantry(val label: String) : Stocked

open class Provision {
    @get:OnlyAdmins
    open val content: String = "straw"
}

@ReflectiveAccess
class Sideboard(val label: String) {
    companion object : Provision() {
        override val content: String = "gold"
    }
}

open class Cupboard {
    companion object {
        @OnlyAdmins
        val label: String = "gold"
    }
}

@ReflectiveAccess
class Dumbwaiter(val label: String) : Cupboard()

class Niche(@JvmField val label: String) {
    companion object {
        @OnlyAdmins
        val label: String
            get() = "gold"
    }
}

class Bureau(private val label: String) {
    fun label(): String = label

    @OnlyAdmins
    fun describe(): String = "gold"
}

class Cabinet(val label: String) {
    @OnlyAdmins
    fun describe(): String = motto

    companion object {
        private val motto: String = "label"
    }
}

// a getter whose name Kotlin does not capitalize as others do

class Etui(private val label: String, @get:OnlyAdmins val élan: String) {
    fun isEmpty() = label.isEmpty()
}

// a getter with the name of its property, beside a field that has none

class Gate(private val open: Boolean, @get:OnlyAdmins val isLocked: Boolean) {
    fun isPassable() = if (open) "yes" else "no"
}

// a getter that an interface restricts, whose name Kotlin does not capitalize as others do

interface Elegant {
    @OnlyAdmins
    val élan: String
}

@Introspected
class Reticule(val label: String) : Elegant {
    @get:GraphQLName("body")
    override val élan: String = "gold"
}

// a type that only an administrator may read, but for its label

/**
 * An annotation that permits everyone, wherever it is.
 */
@PermitAll
annotation class Everyone

@OnlyAdmins
class Coffer(@get:Everyone val label: String, private val content: String) {
    @Everyone
    fun describe(): String = "a coffer"

    fun length() = content.length
}

@OnlyAdmins
class Strongbox(@field:Everyone val label: String) {
    val content: String = "gold"

    @field:Everyone
    val isContent: Boolean = true
}

open class Dresser {
    @Everyone
    private val content: String = "straw"
}

@OnlyAdmins
class Casket(@get:Everyone val label: String) : Dresser() {
    fun getContent(): String = "gold"
}

@OnlyAdmins
class Reliquary(@get:Everyone val label: String, private val content: String) : Dresser() {
    fun length() = content.length
}

@OnlyAdmins
class Tabernacle(@get:Everyone val label: String) {
    val content: String = "gold"

    companion object {
        @field:Everyone
        val content: String = "straw"
    }
}

abstract class Lined<T>(@field:Everyone val label: T)

interface Labelled {
    val label: String
}

@OnlyAdmins
class Ark : Lined<String>("label"), Labelled {
    val content: String = "gold"
}

@OnlyAdmins
class Beacon {
    @get:Everyone
    val isContent: Boolean = true

    @get:Everyone
    val label: String = "label"

    companion object {
        @JvmStatic
        val content: String = "gold"
    }
}

@OnlyAdmins
@Introspected(annotationMetadata = false)
class Lighthouse(@get:Everyone val label: String) {
    @get:Everyone
    val isLit: Boolean = true
}

@OnlyAdmins
class Chalice {
    @field:Everyone
    @Deprecated("Kotlin gives this annotation to a method of its own")
    @JvmField
    val label: String = "label"

    val content: String = "gold"
}

interface Inscribed {
    @Everyone
    val label: String
}

@OnlyAdmins
class Monstrance(override val label: String) : Inscribed {
    fun getContent(): String = "gold"

    @Everyone
    fun getContent(level: Int): String = "straw $level"
}

@OnlyAdmins
class Shrine {
    @get:Everyone
    val label: String = lazy { "label" }.value

    val content: String = "gold"
}

@OnlyAdmins
object Sanctum {
    @JvmStatic
    @Everyone
    val label: String = "label"

    val content: String = "gold"
}

open class Shelf {
    @field:Everyone
    open val content: String = "straw"
}

@OnlyAdmins
class Vault(@get:Everyone val label: String) : Shelf() {
    override val content: String
        get() = "gold"
}

@OnlyAdmins
class Treasury(@get:Everyone val ofGetter: String, @field:Everyone val ofField: String, val content: String) {
    @Everyone
    val ofProperty: String = "label"

    @Everyone
    internal val ofInternal: String = "label"

    @Everyone
    private val ofPrivate: String = "label"

    fun length() = ofPrivate.length

    @Everyone
    val ofCode: Code = Code("label")
}

// a type without an annotation overrides a property that everyone may read

open class Commode {
    @field:Everyone
    open val content: String = "straw"
}

open class Bombe : Commode() {
    override val content: String = "gold"
}

@RolesAllowed("ADMIN")
@ReflectiveAccess
class Chiffonier(@get:Everyone val label: String) : Bombe()

// the introspection reads the field, rather than the getter beside it

@Introspected(accessKind = [Introspected.AccessKind.FIELD], annotationMetadata = false)
@RolesAllowed("ADMIN")
class Coffret(@JvmField @field:Everyone val label: String) {
    @JvmField
    val content: String = "gold"

    @Everyone
    fun getContent(): String = "straw"
}

// everyone may set it

@Introspected
@RolesAllowed("ADMIN")
class Cistern(@get:Everyone val label: String) {
    @set:Everyone
    var content: String = "gold"
}

// its setter is setContent()

@Introspected
@RolesAllowed("ADMIN")
class Sluice(@get:Everyone val label: String) {
    @set:Everyone
    var isContent: Boolean = true
}

// others may set it than read it

@Introspected
class Tallboy {
    @get:OnlyAdmins
    @set:RolesAllowed("USER")
    var content: String = "gold"
}

@Introspected
@RolesAllowed("USER")
class Breakfront(val label: String) {
    @get:OnlyAdmins
    val content: String = "gold"
}

// the field has another annotation than its getter

@RolesAllowed("USER")
annotation class OnlyUsers

@Introspected
class Lowboy {
    @field:OnlyUsers
    @get:OnlyAdmins
    val content: String = "gold"
}

// the property has the annotation, in a type that is not checked as its interface has another one

interface Tagged {
    @get:OnlyAdmins
    val label: String
}

@Introspected
@RolesAllowed("ADMIN")
class Credenza(override val label: String) : Tagged {
    @property:OnlyUsers
    val content: String = "gold"
}

@Introspected
@RolesAllowed("ADMIN")
open class Armoire(override val label: String, @OnlyUsers val content: String) : Tagged

// the parameter of the constructor is not the property, which a superclass has

open class WithSetter {
    @set:OnlyUsers
    open var content: String = "gold"
}

@Introspected
@RolesAllowed("ADMIN")
class Highboy(override val label: String, @OnlyUsers content: String) : WithSetter(), Tagged {
    init {
        this.content = content
    }
}

// a class that is not introspected is read through the introspection of its superclass

@Introspected
open class Etagere(override val label: String, @OnlyUsers open val content: String) : Tagged

// the parameter of the constructor only has the name of the property, which has the annotation of a member that
// does not read it

@Introspected
@RolesAllowed("ADMIN")
class Vitrine(val label: String, @OnlyUsers content: String) {
    @set:OnlyUsers
    var content: String = content
}

@Introspected
@RolesAllowed("ADMIN")
class Escritoire(val label: String, @OnlyUsers isContent: Boolean) {
    @set:OnlyUsers
    var isContent: Boolean = isContent
}

@Introspected
@RolesAllowed("ADMIN")
class Secretaire(val label: String, @OnlyUsers content: String) {
    @set:OnlyUsers
    @set:OnlyAdmins
    var content: String = content
}

open class WithMethod<T> {
    @OnlyUsers
    fun withContent(content: String): WithMethod<T> = this
}

@Introspected
@AccessorsStyle(writePrefixes = ["with"])
@RolesAllowed("ADMIN")
class Davenport(val label: String, @OnlyUsers content: String) : WithMethod<String>() {
    val content: String = content
}

@Introspected
@RolesAllowed("ADMIN")
class Hallstand(val label: String, @OnlyUsers content: String) {
    val content: String = content

    @OnlyUsers
    @Introspected.Property
    fun content(content: String): Hallstand = this
}

@Introspected(classes = [Bookcase::class, Bench::class])
@AccessorsStyle(writePrefixes = ["with"])
class Hallway

@RolesAllowed("ADMIN")
class Bookcase(val label: String, @OnlyUsers content: String) {
    val content: String = content

    @OnlyUsers
    fun withContent(content: String): Bookcase = this
}

open class WithField {
    @field:OnlyUsers
    @JvmField
    protected var content: String = "straw"
}

@Introspected
@RolesAllowed("ADMIN")
class Settle(val label: String, @OnlyUsers content: String) : WithField() {
    private val held = content

    fun getContent(): String = held
}

// the parameter of the constructor is the property

@Introspected
@RolesAllowed("ADMIN")
class Ottoman(override val label: String, @OnlyUsers @set:OnlyAdmins var content: String) : Tagged

@Introspected
@RolesAllowed("ADMIN")
class Buffet(override val label: String, @OnlyUsers var content: String) : Tagged {
    @set:OnlyUsers
    var auditContent: String = "straw"
}

open class Annotated {
    @OnlyUsers
    @get:OnlyUsers
    open val content: String = "straw"
}

@Introspected
@RolesAllowed("ADMIN")
class Divan(override val label: String, @OnlyUsers override val content: String) : Annotated(), Tagged

@RolesAllowed("ADMIN")
class Bench(override val label: String, @OnlyUsers override val content: String) : Annotated(), Tagged

// the constructor parameter has the annotation

@Introspected
@RolesAllowed("USER")
class Footlocker(val label: String, @OnlyAdmins val content: String)
