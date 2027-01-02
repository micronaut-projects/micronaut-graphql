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

import example.kotlin.Capsule
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * What only the introspections that KSP writes tell: with kapt they do not describe a constructor that
 * Kotlin hides.
 */
class HiddenConstructorTest {

    @Test
    fun aParameterOfAConstructorThatKotlinHidesHasItsName() {
        val added = Capsule::class.java.declaredConstructors.single { it.isSynthetic }
        assertTrue(added.parameters.none { it.isNamePresent })
        assertTrue(PropertyAccess.isRestricted(Capsule::class.java, "content", null))
        assertFalse(PropertyAccess.isRestricted(Capsule::class.java, "label", null))
    }
}
