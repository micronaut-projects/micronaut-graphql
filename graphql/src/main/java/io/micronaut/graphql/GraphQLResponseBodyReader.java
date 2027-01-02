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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.Headers;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Consumes;
import io.micronaut.http.body.MessageBodyReader;
import io.micronaut.http.codec.CodecException;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.body.JsonMessageHandler;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;

import java.io.InputStream;

/**
 * Reads {@code application/graphql-response+json} bodies as JSON, so that the Micronaut HTTP
 * client can decode the responses of a GraphQL endpoint, the application's own included.
 *
 * @param <T> the type read
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
@Singleton
@RequiresGraphQL
@Consumes(GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON)
final class GraphQLResponseBodyReader<T> implements MessageBodyReader<T> {

    private final JsonMessageHandler<T> json;

    GraphQLResponseBodyReader(JsonMapper jsonMapper) {
        this.json = new JsonMessageHandler<>(jsonMapper);
    }

    @Override
    public boolean isReadable(Argument<T> type, @Nullable MediaType mediaType) {
        return json.isReadable(type, mediaType);
    }

    @Override
    public @Nullable T read(Argument<T> type, @Nullable MediaType mediaType, Headers httpHeaders, ByteBuffer<?> byteBuffer) throws CodecException {
        return json.read(type, mediaType, httpHeaders, byteBuffer);
    }

    @Override
    public @Nullable T read(Argument<T> type, @Nullable MediaType mediaType, Headers httpHeaders, InputStream inputStream) throws CodecException {
        return json.read(type, mediaType, httpHeaders, inputStream);
    }
}
