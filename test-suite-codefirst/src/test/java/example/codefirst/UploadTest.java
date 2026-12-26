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
package example.codefirst;

import io.micronaut.context.annotation.Property;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MediaType;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.http.client.multipart.MultipartBody;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Sends files in multipart requests to annotated methods. The application wires no scalar for them.
 */
@MicronautTest
@Property(name = "graphql.http.multipart.enabled", value = "true")
class UploadTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void aMethodTakesTheFileOfARequest() {
        assertEquals(Map.of("attach", "a.txt = first"), data(
                "{\"query\":\"mutation ($file: Upload!) { attach(file: $file) }\",\"variables\":{\"file\":null}}",
                "{\"0\":[\"variables.file\"]}",
                "first"));
    }

    @Test
    void aMethodTakesAListOfTheFilesOfARequest() {
        assertEquals(Map.of("attachAll", List.of("a.txt = first", "b.txt = second")), data(
                "{\"query\":\"mutation ($files: [Upload!]!) { attachAll(files: $files) }\",\"variables\":{\"files\":[null,null]}}",
                "{\"0\":[\"variables.files.0\"],\"1\":[\"variables.files.1\"]}",
                "first", "second"));
    }

    @Test
    void anInputObjectHasTheFilesOfARequest() {
        assertEquals(Map.of("attachAlbum", "Trip: a.txt = first, b.txt = second"), data(
                "{\"query\":\"mutation ($album: AlbumInput!) { attachAlbum(album: $album) }\",\"variables\":{\"album\":{\"title\":\"Trip\",\"photos\":[null,null]}}}",
                "{\"0\":[\"variables.album.photos.0\"],\"1\":[\"variables.album.photos.1\"]}",
                "first", "second"));
    }

    private Object data(String operations, String map, String... files) {
        MultipartBody.Builder body = MultipartBody.builder().addPart("operations", operations).addPart("map", map);
        for (int i = 0; i < files.length; i++) {
            body.addPart(String.valueOf(i), (char) ('a' + i) + ".txt", MediaType.TEXT_PLAIN_TYPE, files[i].getBytes(StandardCharsets.UTF_8));
        }
        Map<String, Object> response = client.toBlocking().retrieve(HttpRequest.POST("/graphql", body.build())
                .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                .header("GraphQL-Require-Preflight", "true"), Argument.mapOf(String.class, Object.class));
        return response.get("data");
    }
}
