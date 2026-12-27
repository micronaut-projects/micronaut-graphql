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
import io.micronaut.http.HttpRequest;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.http.multipart.CompletedFileUpload;
import io.micronaut.http.multipart.CompletedPart;
import io.micronaut.http.server.multipart.MultipartBody;
import org.jspecify.annotations.Nullable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static io.micronaut.http.HttpStatus.BAD_REQUEST;
import static io.micronaut.http.HttpStatus.REQUEST_ENTITY_TOO_LARGE;
import static io.micronaut.http.HttpStatus.UNPROCESSABLE_ENTITY;
import static io.micronaut.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE;

/**
 * Validates and decodes GraphQL multipart file-upload requests.
 *
 * @since 6.0.0
 */
@Internal
final class GraphQLMultipartParser {

    private GraphQLMultipartParser() {
    }

    static void checkMultipartAccepted(HttpRequest<?> httpRequest,
                                       GraphQLHttpConfiguration.MultipartConfiguration multipartConfiguration) {
        if (!multipartConfiguration.isEnabled()) {
            throw new GraphQLRequestException(UNSUPPORTED_MEDIA_TYPE, "GraphQL multipart requests are not enabled");
        }
        if (multipartConfiguration.isRequirePreflightHeader() && !hasPreflightHeader(httpRequest, multipartConfiguration)) {
            throw new GraphQLRequestException(BAD_REQUEST, "GraphQL multipart requests must include a non-empty "
                    + String.join(", ", multipartConfiguration.getPreflightHeaders()) + " header");
        }
    }

    /**
     * Collects the parts of a request by name. The parts of a request that is rejected, or cancelled
     * meanwhile, are released.
     *
     * @param body       the body of the request
     * @param maxParts   the most parts that the request can have
     * @param ioExecutor releases the parts, which blocks for a file on the disk: they arrive, and are
     *                   cancelled, on threads that must not block
     * @return the parts by name
     */
    static CompletableFuture<Map<String, CompletedPart>> collectParts(MultipartBody body, int maxParts, Executor ioExecutor) {
        CollectedParts collected = new CollectedParts(maxParts, ioExecutor);
        return Flux.from(body)
                .doOnNext(collected::add)
                .then(Mono.fromSupplier(() -> collected.parts))
                .doOnError(e -> collected.release())
                .doOnCancel(collected::release)
                .onErrorMap(GraphQLMultipartParser::requestException)
                .toFuture();
    }

    private static Throwable requestException(Throwable e) {
        if (e instanceof GraphQLRequestException) {
            return e;
        }
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ContentLengthExceededException) {
                // a body, or a part, over the maximum size
                return new GraphQLRequestException(REQUEST_ENTITY_TOO_LARGE, String.valueOf(cause.getMessage()));
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return new GraphQLRequestException(BAD_REQUEST, "Invalid multipart request body");
    }

    static byte[] partToBytes(CompletedPart part) {
        try {
            return part.getBytes();
        } catch (IOException _) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Could not process multipart field: " + part.getName());
        }
    }

    static CompletedPart getRequiredPart(Map<String, CompletedPart> parts, String name) {
        CompletedPart part = parts.get(name);
        if (part == null) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Missing multipart field: " + name);
        }
        return part;
    }

    static void applyMapping(Map<String, Object> multipartMapping,
                             Map<String, CompletedPart> parts,
                             Map<String, @Nullable Object> requestVariables) {
        for (Map.Entry<String, Object> entry : multipartMapping.entrySet()) {
            CompletedPart rawPart = getRequiredPart(parts, entry.getKey());
            if (!(rawPart instanceof CompletedFileUpload uploadedPart)) {
                throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Multipart field is not a file upload: " + entry.getKey());
            }
            for (String variablePath : asVariablePaths(entry.getValue())) {
                injectMultipartVariable(requestVariables, variablePath, uploadedPart);
            }
        }
    }

    private static boolean hasPreflightHeader(HttpRequest<?> httpRequest,
                                              GraphQLHttpConfiguration.MultipartConfiguration configuration) {
        for (String header : configuration.getPreflightHeaders()) {
            String value = httpRequest.getHeaders().get(header);
            if (value != null && !value.isBlank()) {
                return true;
            }
        }
        return false;
    }

    private static List<String> asVariablePaths(Object mappingValue) {
        if (mappingValue instanceof String mappingPath) {
            return List.of(mappingPath);
        }
        if (mappingValue instanceof List<?> mappingPaths) {
            List<String> variablePaths = new ArrayList<>(mappingPaths.size());
            for (Object mappingPath : mappingPaths) {
                if (mappingPath instanceof String stringPath) {
                    variablePaths.add(stringPath);
                    continue;
                }
                throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Invalid multipart mapping payload");
            }
            return variablePaths;
        }
        throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Invalid multipart mapping payload");
    }

    @SuppressWarnings("unchecked")
    private static void injectMultipartVariable(Map<String, @Nullable Object> variables, String variablePath, CompletedPart part) {
        String[] pathSegments = variablePath.split("\\.", -1);
        if (pathSegments.length < 2 || !"variables".equals(pathSegments[0])) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unsupported multipart variable path: " + variablePath);
        }

        Object current = variables;
        for (int i = 1; i < pathSegments.length - 1; i++) {
            String segment = pathSegments[i];
            if (current instanceof Map<?, ?> currentMap) {
                if (!currentMap.containsKey(segment)) {
                    throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
                }
                current = ((Map<String, Object>) currentMap).get(segment);
            } else if (current instanceof List<?> currentList) {
                current = currentList.get(parsePathIndex(segment, currentList.size(), variablePath));
            } else {
                throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
            }
        }

        String leafSegment = pathSegments[pathSegments.length - 1];
        if (current instanceof Map<?, ?> currentMap) {
            replaceMultipartMapLeaf((Map<String, Object>) currentMap, leafSegment, variablePath, part);
            return;
        }
        if (current instanceof List<?> currentList) {
            replaceMultipartListLeaf((List<Object>) currentList, leafSegment, variablePath, part);
            return;
        }
        throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
    }

    private static void replaceMultipartMapLeaf(Map<String, Object> currentMap, String leafSegment, String variablePath, CompletedPart part) {
        Object existing = currentMap.get(leafSegment);
        if (existing != null || !currentMap.containsKey(leafSegment)) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Invalid multipart variable path: " + variablePath);
        }
        currentMap.put(leafSegment, part);
    }

    private static void replaceMultipartListLeaf(List<Object> currentList, String leafSegment, String variablePath, CompletedPart part) {
        int index = parsePathIndex(leafSegment, currentList.size(), variablePath);
        if (currentList.get(index) != null) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Invalid multipart variable path: " + variablePath);
        }
        currentList.set(index, part);
    }

    private static int parsePathIndex(String segment, int size, String variablePath) {
        try {
            int index = Integer.parseInt(segment);
            if (index < 0 || index >= size) {
                throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
            }
            return index;
        } catch (NumberFormatException _) {
            throw new GraphQLRequestException(UNPROCESSABLE_ENTITY, "Unknown multipart variable path: " + variablePath);
        }
    }

    /**
     * The parts of a request that have arrived.
     */
    private static final class CollectedParts {

        private final Map<String, CompletedPart> parts = new LinkedHashMap<>();
        private final int maxParts;
        private final Executor ioExecutor;
        private boolean released;

        CollectedParts(int maxParts, Executor ioExecutor) {
            this.maxParts = maxParts;
            this.ioExecutor = ioExecutor;
        }

        synchronized void add(CompletedPart part) {
            if (released) {
                // it arrived as the request was cancelled
                release(part);
            } else if (parts.size() >= maxParts) {
                release(part);
                throw new GraphQLRequestException(BAD_REQUEST, "Multipart request has more than " + maxParts + " parts");
            } else if (parts.putIfAbsent(part.getName(), part) != null) {
                release(part);
                throw new GraphQLRequestException(BAD_REQUEST, "Duplicate multipart field: " + part.getName());
            }
        }

        synchronized void release() {
            released = true;
            parts.values().forEach(this::release);
            parts.clear();
        }

        private void release(CompletedPart part) {
            try {
                part.closeAsync(ioExecutor);
            } catch (RejectedExecutionException _) {
                // the executor is shut down, as the application stops
                try {
                    part.close();
                } catch (IOException _) {
                    // there is nothing more to release
                }
            }
        }
    }
}
