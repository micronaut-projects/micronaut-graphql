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
import graphql.GraphQL;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.TypeRuntimeWiring;
import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.graphql.GraphQLUploadScalar;
import io.micronaut.http.MediaType;
import io.micronaut.http.multipart.CompletedFileUpload;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
// end::imports[]

/**
 * Builds the {@code GraphQL} bean of the example of multipart uploads, which wires the {@code Upload} scalar.
 */
@Factory
@Requires(property = "spec.name", value = "UploadTest")
public class UploadFactory {

    private final Map<String, String> stored = new ConcurrentHashMap<>();

    @Bean
    @Singleton
    @Replaces(value = GraphQL.class, factory = GraphQLFactory.class)
    public GraphQL graphQL(ResourceResolver resourceResolver) {
        SchemaParser schemaParser = new SchemaParser();
        TypeDefinitionRegistry typeRegistry = new TypeDefinitionRegistry();
        for (String schema : List.of("classpath:schema.graphqls", "classpath:upload.graphqls")) {
            typeRegistry.merge(schemaParser.parse(new InputStreamReader(
                    resourceResolver.getResourceAsStream(schema).orElseThrow(), StandardCharsets.UTF_8)));
        }

        // tag::wiring[]
        RuntimeWiring runtimeWiring = RuntimeWiring.newRuntimeWiring()
                .scalar(GraphQLUploadScalar.UPLOAD)
                .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                        .dataFetcher("upload", env -> {
                            Map<String, Object> input = env.getArgument("input");
                            for (Object file : (List<?>) input.get("files")) {
                                CompletedFileUpload upload = (CompletedFileUpload) file;
                                try (InputStream content = upload.getInputStream()) {
                                    store(upload.getFilename(), upload.getContentType().orElse(null), content);
                                }
                            }
                            return true;
                        }))
                .build();
        // end::wiring[]

        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(typeRegistry, runtimeWiring)).build();
    }

    /**
     * @return the content type and the content of each file stored, by file name
     */
    public Map<String, String> stored() {
        return stored;
    }

    private void store(String name, @Nullable MediaType contentType, InputStream content) throws IOException {
        stored.put(name, (contentType == null ? "" : contentType.getName()) + ":" + new String(content.readAllBytes(), StandardCharsets.UTF_8));
    }
}
