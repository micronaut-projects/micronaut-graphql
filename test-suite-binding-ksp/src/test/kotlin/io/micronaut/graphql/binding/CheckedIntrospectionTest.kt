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

import example.kotlin.Breakfront
import example.kotlin.Credenza
import example.kotlin.Tallboy
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.graphql.annotation.GraphQLAccessChecked
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * KSP shows the annotations of a Kotlin class, unlike kapt, which marks none.
 */
class CheckedIntrospectionTest {

    @Test
    fun theIntrospectionOfATypeWhoseAccessAnnotationsItCarriesIsMarkedAsChecked() {
        assertEquals(
            mapOf(Breakfront::class to true, Tallboy::class to false, Credenza::class to false),
            listOf(Breakfront::class, Tallboy::class, Credenza::class)
                .associateWith { BeanIntrospection.getIntrospection(it.java).hasDeclaredAnnotation(GraphQLAccessChecked::class.java) }
        )
    }
}
