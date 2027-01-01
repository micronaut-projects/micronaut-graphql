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
package io.micronaut.graphql

import example.kotlin.Ark
import example.kotlin.Attic
import example.kotlin.Bag
import example.kotlin.Barrel
import example.kotlin.Basket
import example.kotlin.Beacon
import example.kotlin.Bin
import example.kotlin.Binder
import example.kotlin.Box
import example.kotlin.Bucket
import example.kotlin.Bureau
import example.kotlin.Cabinet
import example.kotlin.Can
import example.kotlin.Capsule
import example.kotlin.Carton
import example.kotlin.Cask
import example.kotlin.Casket
import example.kotlin.Cellar
import example.kotlin.Chalice
import example.kotlin.Code
import example.kotlin.Coffer
import example.kotlin.Compartment
import example.kotlin.Creel
import example.kotlin.Crock
import example.kotlin.Drawer
import example.kotlin.Dumbwaiter
import example.kotlin.Envelope
import example.kotlin.Etui
import example.kotlin.Flagon
import example.kotlin.Flask
import example.kotlin.Folder
import example.kotlin.Gate
import example.kotlin.Hamper
import example.kotlin.Hatbox
import example.kotlin.Hutch
import example.kotlin.Jar
import example.kotlin.Jug
import example.kotlin.Keg
import example.kotlin.Lamp
import example.kotlin.Larder
import example.kotlin.Letter
import example.kotlin.Lighthouse
import example.kotlin.Locker
import example.kotlin.Loft
import example.kotlin.Monstrance
import example.kotlin.Niche
import example.kotlin.Packet
import example.kotlin.Pan
import example.kotlin.Pannier
import example.kotlin.Pantry
import example.kotlin.Parcel
import example.kotlin.Pitcher
import example.kotlin.Pot
import example.kotlin.Pouch
import example.kotlin.Reliquary
import example.kotlin.Reticule
import example.kotlin.Safe
import example.kotlin.Sanctum
import example.kotlin.Scale
import example.kotlin.Scullery
import example.kotlin.Shrine
import example.kotlin.Strongbox
import example.kotlin.Switch
import example.kotlin.Tabernacle
import example.kotlin.Tin
import example.kotlin.Treasury
import example.kotlin.Trunk
import example.kotlin.Vault
import example.kotlin.Vial
import example.kotlin.Warehouse
import graphql.GraphQL
import graphql.schema.GraphQLCodeRegistry
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import io.micronaut.graphql.binding.PropertyAccess
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The properties of Kotlin classes that an access annotation restricts, wherever Kotlin puts it.
 */
class RestrictedPropertiesTest {

    private val restricted = listOf(
        // the annotation is not on the constructor that the introspection describes
        Locker("label", GOLD), Trunk("label", GOLD), Parcel.of("label", GOLD), Packet("label", GOLD), Pouch("label", GOLD),
        Envelope("label", GOLD), Folder("label", arrayOf(GOLD)), Letter("label", GOLD),
        Binder("label", arrayOf(GOLD)), Scale("label", 1),
        Capsule(Code("a"), "label", GOLD), Barrel("label", GOLD), Warehouse().Shelf("label", GOLD), Compartment.LEFT,
        // it is on the property, its getter or its field
        Bag("label"), Basket("label"), Bucket("label", GOLD), Bin("label"), Box("label", GOLD), Carton("label", GOLD), Safe("label", GOLD),
        Vial("label", Code(GOLD)), Flask("label", GOLD), Drawer("label"), Jar("label", GOLD), Pot("label", GOLD),
        Switch("label", true), Lamp("label", true), Flagon("label"), Pitcher("label"), Cask("label"), Crock("label", GOLD),
        Jug("label", GOLD), Keg("label", GOLD), Hamper("label"), Hatbox("label").apply { content = GOLD }, Pannier(1), Hutch("label"),
        // it is on the property of a companion object
        Larder("label"), Cellar("label"), Pantry("label"), Attic("label"), Scullery("label"), Loft("label"),
        // it is on the type, and another member has one that permits everyone
        Coffer("label", GOLD), Strongbox("label"), Casket("label"), Treasury("label", "label", GOLD), Vault("label"),
        Reliquary("label", GOLD), Tabernacle("label"), Ark(), Shrine(), Sanctum, Beacon(), Chalice(),
        Monstrance("label")
    )

    @Test
    fun aRestrictedPropertyIsNotReadWithoutTheRole() {
        assertEquals(emptyList<String>(), restricted.filter { read(it, "content") != null }.map { it.javaClass.simpleName })
    }

    @Test
    fun anotherPropertyOfTheTypeIsRead() {
        val annotated = listOf(Bag("label"), Basket("label"), Bucket("label", GOLD), Bin("label"), Box("label", GOLD), Carton("label", GOLD),
            Safe("label", GOLD), Vial("label", Code(GOLD)), Flask("label", GOLD), Drawer("label"), Jar("label", GOLD), Pot("label", GOLD),
            Switch("label", true), Lamp("label", true), Flagon("label"), Pitcher("label"), Cask("label"), Crock("label", GOLD),
            Jug("label", GOLD), Keg("label", GOLD), Hatbox("label").apply { content = GOLD }, Coffer("label", GOLD), Strongbox("label"),
            Casket("label"), Vault("label"), Creel("label"), Hutch("label"), Larder("label"), Cellar("label"), Pantry("label"), Attic("label"), Scullery("label"), Loft("label"),
            Dumbwaiter("label"), Reliquary("label", GOLD), Tabernacle("label"), Ark(), Shrine(), Sanctum, Beacon(), Chalice(),
            Monstrance("label"), Niche("label"), Bureau("label"), Reticule("label"), Tin("label", GOLD), Can("label", GOLD), Pan("label"),
            // the introspection describes every constructor, so it has the names of their parameters
            Pouch("label", GOLD))

        assertEquals(emptyList<String>(), annotated.filter { read(it, "label") != "label" }.map { it.javaClass.simpleName })
    }

    @Test
    fun aRestrictedPropertyIsNotReadByTheNameOfItsGetter() {
        assertNull(read(Switch("label", true), "isContent"))
        assertNull(read(Bag("label"), "getContent"))
        assertNull(read(Pot("label", GOLD), "getContent"))
    }

    @Test
    fun aRestrictedPropertyIsNotReadByAnotherNameThatItHasInTheSchema() {
        assertNull(read(Tin("label", GOLD), "body"))
        assertNull(read(Can("label", GOLD), "body"))
        assertNull(read(Pan("label"), "body"))
    }

    @Test
    fun aRestrictedGetterRestrictsItsOwnPropertyOnly() {
        assertTrue(PropertyAccess.isRestricted(Etui::class.java, "élan", null)) { "Kotlin does not capitalize its first letter" }
        assertFalse(PropertyAccess.isRestricted(Etui::class.java, "label", null))
        assertTrue(PropertyAccess.isRestricted(Reticule::class.java, "élan", null))
        assertTrue(PropertyAccess.isRestricted(Gate::class.java, "isLocked", null))
        assertFalse(PropertyAccess.isRestricted(Gate::class.java, "open", null))
        assertFalse(PropertyAccess.isRestricted(Cabinet::class.java, "motto", null))
        assertFalse(PropertyAccess.isRestricted(Lighthouse::class.java, "isLit", null)) { "its getter has its name" }
    }

    @Test
    fun aPropertyOfARestrictedTypeIsReadIfItsOwnAnnotationPermitsIt() {
        val permitted = listOf("ofGetter", "ofField", "ofProperty", "ofInternal", "ofPrivate", "ofCode")

        assertEquals(permitted, permitted.filter { read(Treasury("label", "label", GOLD), it) == "label" })
    }

    /**
     * @return the value of a field, or `null` if a request without a user may not read it
     */
    private fun read(source: Any, field: String): Any? {
        val wiring = RuntimeWiring.newRuntimeWiring()
            .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().defaultDataFetcher(MicronautBeanPropertyDataFetcher.factory(null)))
            .type("Query") { it.dataFetcher("item") { source } }
            .build()
        // GraphQL Java looks for a getter that starts with is for a Boolean only
        val type = if (source is Switch || source is Lamp) "Boolean" else "String"
        val definitions = SchemaParser().parse("""
            type Query { item: Item }
            type Item { ${listOf("ofGetter", "ofField", "ofProperty", "ofInternal", "ofPrivate", "ofCode").joinToString(" ") { "$it: String" }}
                label: String body: String content: $type getContent: $type isContent: $type }
        """)
        val schema = SchemaGenerator().makeExecutableSchema(definitions, wiring)
        val result = GraphQL.newGraphQL(schema).build().execute("{ item { $field } }")
        val item = result.getData<Map<String, Map<String, Any?>>>()!!.getValue("item")
        // a value that was read as null, or that could not be read, would prove nothing
        val denied = if (item[field] == null) listOf(GraphQLErrorType.UNAUTHORIZED to listOf("item", field)) else emptyList()
        assertEquals(denied, result.errors.map { it.errorType to it.path }) { "${source.javaClass.simpleName}.$field: $result" }
        return item[field]
    }

    companion object {
        private const val GOLD = "gold"
    }
}
