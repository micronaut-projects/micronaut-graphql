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
package io.micronaut.graphql;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.CoercingSerializeException;
import graphql.schema.GraphQLScalarType;
import io.micronaut.http.multipart.CompletedFileUpload;

import java.util.Locale;

/**
 * The {@code Upload} scalar of the
 * <a href="https://github.com/jaydenseric/graphql-multipart-request-spec">GraphQL multipart request specification</a>:
 * a file of a multipart request, which a data fetcher receives as a {@link CompletedFileUpload}.
 * The schema of {@link io.micronaut.graphql.annotation.GraphQLApi} beans has it wherever it declares
 * {@code scalar Upload}, and a code-first schema declares it for a {@code CompletedFileUpload}. An
 * application that builds its own {@code GraphQL} bean declares the scalar in its schema, and adds
 * {@link #UPLOAD} to the runtime wiring:
 *
 * <pre>{@code
 * RuntimeWiring.newRuntimeWiring()
 *     .scalar(GraphQLUploadScalar.UPLOAD)
 *     ...
 * }</pre>
 *
 * <p>An {@code Upload} value can only be a file that a multipart request maps to a variable, see
 * {@code graphql.http.multipart.enabled}. It cannot be written in the document, nor be given as
 * JSON, and it cannot be the type of an output field.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
public final class GraphQLUploadScalar {

    /**
     * The name of the scalar, {@value}.
     */
    public static final String NAME = "Upload";

    /**
     * The {@code Upload} scalar, whose values are {@link CompletedFileUpload} instances.
     */
    public static final GraphQLScalarType UPLOAD = GraphQLScalarType.newScalar()
            .name(NAME)
            .description("A file of a GraphQL multipart request")
            .coercing(new UploadCoercing())
            .build();

    private GraphQLUploadScalar() {
    }

    /**
     * Accepts a file of a multipart request as a variable value, and nothing else.
     */
    private static final class UploadCoercing implements Coercing<CompletedFileUpload, Void> {

        @Override
        public Void serialize(Object dataFetcherResult, GraphQLContext graphQLContext, Locale locale) {
            throw new CoercingSerializeException("Upload is an input type: a field cannot return it");
        }

        @Override
        public CompletedFileUpload parseValue(Object input, GraphQLContext graphQLContext, Locale locale) {
            if (input instanceof CompletedFileUpload upload) {
                return upload;
            }
            throw new CoercingParseValueException("Upload must be a file of a multipart request");
        }

        @Override
        public CompletedFileUpload parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext graphQLContext, Locale locale) {
            throw new CoercingParseLiteralException("Upload must be a file of a multipart request, given as a variable");
        }
    }
}
