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

    static CompletableFuture<Map<String, CompletedPart>> collectParts(MultipartBody body) {
        return collectParts(body, GraphQLHttpConfiguration.MultipartConfiguration.DEFAULT_MAX_PARTS);
    }

    static CompletableFuture<Map<String, CompletedPart>> collectParts(MultipartBody body, int maxParts) {
        Map<String, CompletedPart> collected = new LinkedHashMap<>();
        return Flux.from(body)
                .doOnNext(part -> {
                    synchronized (collected) {
                        if (collected.size() >= maxParts) {
                            discardQuietly(part);
                            throw new GraphQLRequestException(BAD_REQUEST, "Multipart request has more than " + maxParts + " parts");
                        }
                        if (collected.putIfAbsent(part.getName(), part) != null) {
                            discardQuietly(part);
                            throw new GraphQLRequestException(BAD_REQUEST, "Duplicate multipart field: " + part.getName());
                        }
                    }
                })
                .then(Mono.fromSupplier(() -> collected))
                .doOnError(e -> discardAll(collected))
                .doOnCancel(() -> discardAll(collected))
                .onErrorMap(GraphQLMultipartParser::requestException)
                .toFuture();
    }

    private static void discardAll(Map<String, CompletedPart> parts) {
        synchronized (parts) {
            parts.values().forEach(GraphQLMultipartParser::discardQuietly);
            parts.clear();
        }
    }

    private static void discardQuietly(CompletedPart part) {
        try {
            part.close();
        } catch (IOException _) {
            // best-effort cleanup of rejected or cancelled multipart parts
        }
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
}
