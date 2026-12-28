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

import io.micronaut.context.BeanContext
import io.micronaut.graphql.client.interceptor.PreparedOperation
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

@MicronautTest
class NodeClientTest {

    @Inject
    lateinit var context: BeanContext

    @Test
    fun theTypeNameIsAddedForSealedTypes() {
        assertEquals("{ node { __typename id ... on Book { related { __typename id } } } }", document("sealedClass"))
        assertEquals("{ node { __typename id } }", document("sealedInterface"))
    }

    @Test
    fun theOperationNameIsRecordedAndNotSentForADocumentOfOneOperation() {
        assertEquals("Nodes", operation("named").stringValue(PreparedOperation::class.java, "operationName").get())
        assertFalse(operation("named").booleanValue(PreparedOperation::class.java, "sendOperationName").get())
        assertFalse(operation("sealedInterface").stringValue(PreparedOperation::class.java, "operationName").isPresent)
    }

    private fun document(method: String): String =
        operation(method).stringValue(PreparedOperation::class.java, "document").get()

    private fun operation(method: String) =
        context.getBeanDefinition(NodeClient::class.java).getRequiredMethod<Any>(method)
}
