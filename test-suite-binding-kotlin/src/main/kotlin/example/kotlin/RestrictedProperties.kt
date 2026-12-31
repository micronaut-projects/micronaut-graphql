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
import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.annotation.ReflectiveAccess
import io.micronaut.graphql.annotation.GraphQLName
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
