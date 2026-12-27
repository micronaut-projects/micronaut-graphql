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
package io.micronaut.graphql.docs

import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant

@MicronautTest
class EditionClientTest {

    @Inject
    lateinit var client: EditionClient

    @Test
    fun nextEdition() {
        // tag::usage[]
        val published = Instant.parse("2026-12-25T10:15:30Z")
        val next = client.nextEdition(EpochSeconds(published)).instant
        // end::usage[]
        assertEquals(Instant.parse("2026-12-26T10:15:30Z"), next)
    }
}
