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
import groovy.transform.CompileStatic
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.Mutation
import io.micronaut.http.MediaType
import io.micronaut.http.multipart.CompletedFileUpload
import org.jspecify.annotations.Nullable

import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
// end::imports[]

// tag::clazz[]
@GraphQLApi
@CompileStatic
class UploadApi {
    // end::clazz[]

    private final Map<String, String> stored = new ConcurrentHashMap<>()

    // tag::clazz[]
    @Mutation
    boolean upload(UploadInput input) {
        for (CompletedFileUpload upload : input.files()) {
            upload.inputStream.withCloseable { InputStream content ->
                store(upload.filename, upload.contentType.orElse(null), content)
            }
        }
        true
    }
    // end::clazz[]

    /**
     * @return the content type and the content of each file stored, by file name
     */
    Map<String, String> stored() {
        stored
    }

    private void store(String name, @Nullable MediaType contentType, InputStream content) {
        stored[name] = (contentType == null ? "" : contentType.name) + ":" + new String(content.readAllBytes(), StandardCharsets.UTF_8)
    }
// tag::clazz[]
}
// end::clazz[]
