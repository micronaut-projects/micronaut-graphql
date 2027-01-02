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

import io.micronaut.http.multipart.CompletedFileUpload;
import org.eclipse.microprofile.graphql.GraphQLApi;
import org.eclipse.microprofile.graphql.Mutation;
import org.eclipse.microprofile.graphql.Name;
import org.eclipse.microprofile.graphql.NonNull;

import java.util.stream.Collectors;

/**
 * Takes files of multipart requests.
 */
@GraphQLApi
public class DossierApi {

    @Mutation
    public String fileDossier(@Name("cover") @NonNull CompletedFileUpload cover, @Name("dossier") Dossier dossier) {
        return dossier.getTitle() + ": " + cover.getFilename() + ", "
            + dossier.getPhotos().stream().map(CompletedFileUpload::getFilename).collect(Collectors.joining(", "));
    }
}
