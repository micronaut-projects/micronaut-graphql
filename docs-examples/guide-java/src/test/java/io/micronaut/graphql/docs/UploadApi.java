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
package io.micronaut.graphql.docs;

// tag::imports[]
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.http.MediaType;
import io.micronaut.http.multipart.CompletedFileUpload;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
// end::imports[]

// tag::clazz[]
@GraphQLApi
public class UploadApi {
    // end::clazz[]

    private final Map<String, String> stored = new ConcurrentHashMap<>();

    // tag::clazz[]
    @Mutation
    public boolean upload(UploadInput input) throws IOException {
        for (CompletedFileUpload upload : input.files()) {
            try (InputStream content = upload.getInputStream()) {
                store(upload.getFilename(), upload.getContentType().orElse(null), content);
            }
        }
        return true;
    }
    // end::clazz[]

    /**
     * @return the content type and the content of each file stored, by file name
     */
    public Map<String, String> stored() {
        return stored;
    }

    private void store(String name, @Nullable MediaType contentType, InputStream content) throws IOException {
        stored.put(name, (contentType == null ? "" : contentType.getName()) + ":" + new String(content.readAllBytes(), StandardCharsets.UTF_8));
    }
// tag::clazz[]
}
// end::clazz[]
