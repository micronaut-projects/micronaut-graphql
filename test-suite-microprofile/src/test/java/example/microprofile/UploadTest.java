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
package example.microprofile;

import io.micronaut.context.annotation.Property;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.multipart.MultipartBody;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

@MicronautTest
@Property(name = "graphql.http.multipart.enabled", value = "true")
class UploadTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void anArgumentAndAnInputFieldTakeTheFilesOfARequest() {
        MultipartBody body = MultipartBody.builder()
            .addPart("operations", "{\"query\":\"mutation ($cover: Upload!, $dossier: DossierInput) { fileDossier(cover: $cover, dossier: $dossier) }\","
                + "\"variables\":{\"cover\":null,\"dossier\":{\"title\":\"Loki\",\"photos\":[null,null]}}}")
            .addPart("map", "{\"0\":[\"variables.cover\",\"variables.dossier.photos.0\"],\"1\":[\"variables.dossier.photos.1\"]}")
            .addPart("0", "a.png", MediaType.IMAGE_PNG_TYPE, "first".getBytes(StandardCharsets.UTF_8))
            .addPart("1", "b.png", MediaType.IMAGE_PNG_TYPE, "second".getBytes(StandardCharsets.UTF_8))
            .build();

        String response = client.toBlocking().retrieve(HttpRequest.POST("/graphql", body)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            .header("GraphQL-Require-Preflight", "true"));

        assertEquals("{\"data\":{\"fileDossier\":\"Loki: a.png, a.png, b.png\"}}", response);
    }
}
