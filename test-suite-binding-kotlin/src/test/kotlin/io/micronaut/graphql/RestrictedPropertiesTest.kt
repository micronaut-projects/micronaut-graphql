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
import example.kotlin.Armoire
import example.kotlin.Attic
import example.kotlin.Bag
import example.kotlin.Barrel
import example.kotlin.Basket
import example.kotlin.Beacon
import example.kotlin.Bench
import example.kotlin.Bin
import example.kotlin.Binder
import example.kotlin.Bookcase
import example.kotlin.Box
import example.kotlin.Breakfront
import example.kotlin.Bucket
import example.kotlin.Buffet
import example.kotlin.Bureau
import example.kotlin.Cabinet
import example.kotlin.Can
import example.kotlin.Capsule
import example.kotlin.Carton
import example.kotlin.Cask
import example.kotlin.Casket
import example.kotlin.Cellar
import example.kotlin.Chalice
import example.kotlin.Chiffonier
import example.kotlin.Cistern
import example.kotlin.Code
import example.kotlin.Coffer
import example.kotlin.Coffret
import example.kotlin.Compartment
import example.kotlin.Credenza
import example.kotlin.Creel
import example.kotlin.Crock
import example.kotlin.Davenport
import example.kotlin.Divan
import example.kotlin.Drawer
import example.kotlin.Dumbwaiter
import example.kotlin.Envelope
import example.kotlin.Escritoire
import example.kotlin.Etagere
import example.kotlin.Etui
import example.kotlin.Flagon
import example.kotlin.Flask
import example.kotlin.Folder
import example.kotlin.Footlocker
import example.kotlin.Gate
import example.kotlin.Hallstand
import example.kotlin.Hamper
import example.kotlin.Hatbox
import example.kotlin.Highboy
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
import example.kotlin.Lowboy
import example.kotlin.Monstrance
import example.kotlin.Niche
import example.kotlin.OnlyUsers
import example.kotlin.Ottoman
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
import example.kotlin.Secretaire
import example.kotlin.Settle
import example.kotlin.Shrine
import example.kotlin.Sideboard
import example.kotlin.Sluice
import example.kotlin.Strongbox
import example.kotlin.Switch
import example.kotlin.Tabernacle
import example.kotlin.Tallboy
import example.kotlin.Tin
import example.kotlin.Treasury
import example.kotlin.Trunk
import example.kotlin.Vault
import example.kotlin.Vial
import example.kotlin.Vitrine
import example.kotlin.Warehouse
import graphql.ExecutionInput
import graphql.GraphQL
import graphql.schema.GraphQLCodeRegistry
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.graphql.binding.PropertyAccess
import io.micronaut.graphql.security.GraphQLRolesResolver
import jakarta.annotation.security.RolesAllowed
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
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
        Sideboard("label"),
        // it is on the type, and another member has one that permits everyone
        Coffer("label", GOLD), Strongbox("label"), Casket("label"), Treasury("label", "label", GOLD), Vault("label"),
        Reliquary("label", GOLD), Tabernacle("label"), Ark(), Shrine(), Sanctum, Beacon(), Chalice(),
        Monstrance("label"), Chiffonier("label"), Cistern("label"), Sluice("label")
    )

    @Test
    fun aRestrictedPropertyIsNotReadWithoutTheRole() {
        assertEquals(emptyList<String>(), restricted.filter { read(it, "content") != null }.map { it.javaClass.simpleName })
    }

    @Test
    fun aFieldIsNotReadAsTheGetterBesideItPermitsIt() {
        // the introspection that KSP makes does not read the field, so that the getter is called
        assertNotEquals(GOLD, read(Coffret("label"), "content"))
    }

    @Test
    fun anotherPropertyOfTheTypeIsRead() {
        val annotated = listOf(Bag("label"), Basket("label"), Bucket("label", GOLD), Bin("label"), Box("label", GOLD), Carton("label", GOLD),
            Safe("label", GOLD), Vial("label", Code(GOLD)), Flask("label", GOLD), Drawer("label"), Jar("label", GOLD), Pot("label", GOLD),
            Switch("label", true), Lamp("label", true), Flagon("label"), Pitcher("label"), Cask("label"), Crock("label", GOLD),
            Jug("label", GOLD), Keg("label", GOLD), Hatbox("label").apply { content = GOLD }, Coffer("label", GOLD), Strongbox("label"),
            Casket("label"), Vault("label"), Creel("label"), Hutch("label"), Larder("label"), Cellar("label"), Pantry("label"), Attic("label"), Scullery("label"), Loft("label"),
            Dumbwaiter("label"), Reliquary("label", GOLD), Tabernacle("label"), Ark(), Shrine(), Sanctum, Beacon(), Chalice(),
            Sideboard("label"), Chiffonier("label"), Coffret("label"), Cistern("label"),
            Monstrance("label"), Niche("label"), Bureau("label"), Reticule("label"), Tin("label", GOLD), Can("label", GOLD), Pan("label"),
            // the introspection describes every constructor, so it has the names of their parameters
            Pouch("label", GOLD))

        assertEquals(emptyList<String>(), annotated.filter { read(it, "label") != "label" }.map { it.javaClass.simpleName })
    }

    @Test
    fun aRestrictedPropertyIsNotReadByTheNameOfItsGetter() {
        assertNull(read(Switch("label", true), "isContent"))
        assertNull(read(Sluice("label"), "isContent"))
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

    @Test
    fun aPropertyIsReadByTheUsersThatItsGetterIsFor() {
        assertEquals(listOf("ADMIN"), readers(Breakfront("label"), "content"))
        assertEquals(listOf("USER"), readers(Breakfront("label"), "label"))
        assertFalse("USER" in readers(Footlocker("label", GOLD), "content")) { "the type is for users, unlike the property" }
        assertEquals(listOf("USER"), readers(Footlocker("label", GOLD), "label"))
        assertFalse("USER" in readers(Tallboy(), "content")) { "users may set it only" }
        assertFalse("USER" in readers(Lowboy(), "content")) { "the getter is for admins, unlike the field" }
        assertFalse("USER" in readers(Highboy("label", GOLD), "content")) { "users may set it only" }
        listOf(Vitrine("label", GOLD), Secretaire("label", GOLD), Davenport("label", GOLD), Hallstand("label", GOLD), Bookcase("label", GOLD),
            Settle("label", GOLD)).forEach {
            assertFalse("USER" in readers(it, "content")) { "the parameter of ${it.javaClass.simpleName} is not its property" }
        }
        assertFalse("USER" in readers(Escritoire("label", true), "isContent")) { "the parameter is not the property" }
        listOf(Credenza("label"), Armoire("label", GOLD), Ottoman("label", GOLD), Buffet("label", GOLD), Divan("label", GOLD),
            Bench("label", GOLD)).forEach {
            // kapt does not see the annotation of a property in the class
            val carried = BeanIntrospection.getIntrospection(it.javaClass).getRequiredProperty("content", String::class.java).hasAnnotation(OnlyUsers::class.java)
            assertEquals(if (carried) listOf("USER") else emptyList<String>(), readers(it, "content"))
        }
    }

    @Test
    fun aClassOfAdminsKeepsThePropertyOfItsSuperclassForUsersUnlessItOverridesIt() {
        val content = BeanIntrospection.getIntrospection(Etagere::class.java).getRequiredProperty("content", String::class.java)
        assertTrue(PropertyAccess.isRestricted(OverridingEtagere::class.java, "content", content)) { "its getter has no annotation" }
        // kapt does not see the annotation of a property in the class
        assertEquals(!content.hasAnnotation(OnlyUsers::class.java), PropertyAccess.isRestricted(InheritingEtagere::class.java, "content", content))
    }

    @RolesAllowed("ADMIN")
    private class InheritingEtagere : Etagere("label", GOLD)

    @RolesAllowed("ADMIN")
    private class OverridingEtagere : Etagere("label", "straw") {
        override val content: String
            get() = GOLD
    }

    /**
     * @return the roles that a user may read a field with
     */
    private fun readers(source: Any, field: String): List<String> = listOf("USER", "ADMIN").filter { role ->
        val wiring = RuntimeWiring.newRuntimeWiring()
            .codeRegistry(GraphQLCodeRegistry.newCodeRegistry().defaultDataFetcher(MicronautBeanPropertyDataFetcher.factory(GraphQLRolesResolver { _, _ -> listOf(role) })))
            .type("Query") { it.dataFetcher("item") { source } }
            .build()
        val definitions = SchemaParser().parse("type Query { item: Item } type Item { label: String content: String isContent: Boolean }")
        val query = "{ item { $field } }"
        val result = GraphQL.newGraphQL(SchemaGenerator().makeExecutableSchema(definitions, wiring)).build()
            .execute(ExecutionInput.newExecutionInput(query).graphQLContext(mapOf(GraphQLRequest::class.java to GraphQLRequest.builder(query).build())).build())
        val item = result.getData<Map<String, Map<String, Any?>>>()!!.getValue("item")
        assertEquals(if (item[field] == null) listOf(GraphQLErrorType.FORBIDDEN) else emptyList(), result.errors.map { it.errorType })
        item[field] != null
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
        val type = if (source is Switch || source is Lamp || source is Sluice) "Boolean" else "String"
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
