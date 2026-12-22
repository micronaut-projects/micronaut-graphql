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

import io.micronaut.core.annotation.NonNull;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.http.multipart.CompletedFileUpload;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Takes files of multipart requests.
 */
@GraphQLApi
public class AttachmentApi {

    @Mutation
    public @NonNull String attach(@NonNull CompletedFileUpload file) throws IOException {
        return describe(file);
    }

    @Mutation
    public @NonNull List<@NonNull String> attachAll(@NonNull List<@NonNull CompletedFileUpload> files) throws IOException {
        List<String> descriptions = new ArrayList<>();
        for (CompletedFileUpload file : files) {
            descriptions.add(describe(file));
        }
        return descriptions;
    }

    @Mutation
    public @NonNull String attachAlbum(@NonNull AlbumInput album) throws IOException {
        return album.title() + ": " + String.join(", ", attachAll(album.photos()));
    }

    private static String describe(CompletedFileUpload file) throws IOException {
        try (InputStream content = file.getInputStream()) {
            return file.getFilename() + " = " + new String(content.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
