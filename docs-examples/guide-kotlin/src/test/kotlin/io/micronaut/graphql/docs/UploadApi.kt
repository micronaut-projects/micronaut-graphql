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

// tag::imports[]
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.http.MediaType
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
// end::imports[]

// tag::clazz[]
@GraphQLApi
class UploadApi {
    // end::clazz[]

    private val stored = ConcurrentHashMap<String, String>()

    // tag::clazz[]
    @Mutation
    fun upload(input: UploadInput): Boolean {
        for (upload in input.files) {
            upload.inputStream.use { content ->
                store(upload.filename, upload.contentType.orElse(null), content)
            }
        }
        return true
    }
    // end::clazz[]

    /**
     * @return the content type and the content of each file stored, by file name
     */
    fun stored(): Map<String, String> = stored

    private fun store(name: String, contentType: MediaType?, content: InputStream) {
        stored[name] = "${contentType?.name ?: ""}:${content.readAllBytes().toString(Charsets.UTF_8)}"
    }
// tag::clazz[]
}
// end::clazz[]
