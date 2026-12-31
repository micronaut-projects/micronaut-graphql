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
package io.micronaut.graphql.binding

import example.kotlin.Chest
import example.kotlin.Crate
import example.kotlin.Locker
import example.kotlin.ShelfFilter
import example.kotlin.Trunk
import io.micronaut.graphql.InputValue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class KotlinClassesTest {

    @Test
    fun aClassIsOfKotlinOnlyIfItsCompilerWroteIt() {
        assertTrue(KotlinClasses.isKotlin(ShelfFilter::class.java))
        // the constructors of a Java class are not looked up, as nothing registers them for a native image
        assertFalse(KotlinClasses.isKotlin(InputValue::class.java))
    }

    @Test
    fun aRestrictedConstructorParameterRestrictsThePropertyOfItsName() {
        assertFalse(Chest::class.java.declaredConstructors.single().parameters[1].isNamePresent)
        assertTrue(PropertyAccess.isRestricted(Chest::class.java, "content", null))
        assertFalse(PropertyAccess.isRestricted(Chest::class.java, "label", null))
    }

    @Test
    fun aMethodOfTheCompanionObjectThatIsNoCreatorDoesNotHideTheConstructor() {
        assertEquals("gold", Crate.of("crate", "gold").content)
        assertTrue(PropertyAccess.isRestricted(Crate::class.java, "content", null))
        assertFalse(PropertyAccess.isRestricted(Crate::class.java, "label", null))
    }

    @Test
    fun aConstructorParameterIsNotNamedAsThatOfTheCompanionObject() {
        assertEquals("gold", Locker.of("locker", "gold").content)
        assertTrue(PropertyAccess.isRestricted(Locker::class.java, "content", null))
    }

    @Test
    fun aConstructorParameterIsNotNamedAsThatOfAGenericMethodThatTheCompanionObjectInherits() {
        assertEquals("gold", Trunk.of("trunk", "gold").content)
        assertTrue(PropertyAccess.isRestricted(Trunk::class.java, "content", null))
    }
}
