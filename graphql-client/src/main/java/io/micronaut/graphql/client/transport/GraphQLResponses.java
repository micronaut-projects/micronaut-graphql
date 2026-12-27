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
package io.micronaut.graphql.client.transport;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.client.exceptions.HttpClientResponseException;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * What the transports know of GraphQL responses, including incremental delivery ({@code @defer} / {@code @stream}).
 *
 * @since 6.0.0
 */
@Internal
public final class GraphQLResponses {

    /**
     * The media type of a GraphQL over HTTP response.
     */
    public static final String APPLICATION_GRAPHQL_RESPONSE_JSON = "application/graphql-response+json";

    /**
     * What a GraphQL response needs, for messages.
     */
    public static final String REQUIREMENTS = "it needs data, an object or null, or errors, a non-empty list of errors with messages";

    private static final Argument<Map<String, Object>> MAP = Argument.mapOf(String.class, Object.class);
    private static final String ERRORS = "errors";
    private static final String EXTENSIONS = "extensions";
    private static final int MAX_INDEX_DIGITS = String.valueOf(Integer.MAX_VALUE).length();
    private static final int MAX_MERGE_DEPTH = 64;

    private GraphQLResponses() {
    }

    /**
     * A GraphQL response is an object with data, an object or null, or errors, or both.
     * Its errors, if any, are a non-empty list of errors, each with a message. An incremental
     * delivery payload is not one: see {@link #isIncrementalPayload(JsonNode)}.
     *
     * @param response the body of a response
     * @return whether it is a GraphQL response
     */
    public static boolean isResponse(@Nullable JsonNode response) {
        if (response == null || !response.isObject()) {
            return false;
        }
        if (response.get(ERRORS) != null) {
            return isErrorResponse(response);
        }
        JsonNode data = response.get("data");
        return data != null && (data.isNull() || data.isObject());
    }

    /**
     * What a response of incremental delivery may hold: a GraphQL response, or a later payload
     * with {@code hasNext} or {@code incremental}, whose errors, if any, are a non-empty list of
     * errors with messages, and whose data, if any, is an object or null. Only the responses to an
     * operation with {@code @defer} or {@code @stream} are read this way.
     *
     * @param response a payload of the response
     * @return whether it is a payload of incremental delivery
     */
    public static boolean isIncrementalPayload(@Nullable JsonNode response) {
        if (isResponse(response)) {
            return true;
        }
        if (!isIncrementalResponse(response)) {
            return false;
        }
        if (response.get(ERRORS) != null && !isValidErrors(response.get(ERRORS))) {
            return false;
        }
        JsonNode data = response.get("data");
        return data == null || data.isNull() || data.isObject();
    }

    /**
     * Whether the payload is a GraphQL incremental delivery chunk carrying {@code hasNext}
     * (boolean) or {@code incremental} (array).
     *
     * @param response the body of a response
     * @return whether it is an incremental delivery payload
     */
    public static boolean isIncrementalResponse(@Nullable JsonNode response) {
        if (response == null || !response.isObject()) {
            return false;
        }
        JsonNode hasNext = response.get("hasNext");
        JsonNode incremental = response.get("incremental");
        return (hasNext != null && hasNext.isBoolean()) || (incremental != null && incremental.isArray());
    }

    /**
     * @param payload a payload of incremental delivery
     * @return whether it says that no other follows
     */
    static boolean isLast(JsonNode payload) {
        JsonNode hasNext = payload.get("hasNext");
        return hasNext != null && hasNext.isBoolean() && !hasNext.getBooleanValue();
    }

    /**
     * The body of a response with an error status is taken for a GraphQL response only if it is
     * the response to a request with errors: a non-empty list of errors, each with a message, and
     * data, if any, that is an object or null.
     *
     * @param response the body of a response
     * @return whether it is a GraphQL response with errors
     */
    public static boolean isErrorResponse(@Nullable JsonNode response) {
        if (response == null || !response.isObject()) {
            return false;
        }
        if (!isValidErrors(response.get(ERRORS))) {
            return false;
        }
        JsonNode data = response.get("data");
        return data == null || data.isNull() || data.isObject();
    }

    private static boolean isValidErrors(@Nullable JsonNode errors) {
        if (errors == null || !errors.isArray() || errors.size() == 0) {
            return false;
        }
        for (JsonNode error : errors.values()) {
            JsonNode message = error.isObject() ? error.get("message") : null;
            if (message == null || !message.isString()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Merges an incremental {@code @defer}/{@code @stream} payload into an accumulated response map
     * and returns the resulting response snapshot as a {@link JsonNode}.
     *
     * @param jsonMapper  mapper for tree conversions
     * @param accumulated mutable accumulated response state
     * @param chunk       next payload from the server
     * @return snapshot {@link JsonNode} after merging {@code chunk}
     */
    @SuppressWarnings("unchecked")
    public static JsonNode mergeIncremental(JsonMapper jsonMapper, Map<String, Object> accumulated, JsonNode chunk) {
        Map<String, Object> incoming = toMap(jsonMapper, chunk);
        Object initialData = incoming.get("data");
        if (initialData instanceof Map<?, ?> dataMap) {
            Map<String, Object> target = ensureDataMap(accumulated);
            deepMergeMaps(target, (Map<String, Object>) dataMap, 0);
        } else if (incoming.containsKey("data") && !accumulated.containsKey("data")) {
            accumulated.put("data", initialData);
        }
        appendErrors(accumulated, incoming.get(ERRORS));
        mergeExtensions(accumulated, incoming.get(EXTENSIONS));

        Object incremental = incoming.get("incremental");
        if (incremental instanceof List<?> patches) {
            for (Object patch : patches) {
                if (patch instanceof Map<?, ?> item) {
                    mergePatch(accumulated, item);
                }
            }
        }
        try {
            return jsonMapper.writeValueToTree(accumulated);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void mergePatch(Map<String, Object> accumulated, Map<?, ?> item) {
        List<?> path = item.get("path") instanceof List<?> p ? p : List.of();
        // data of null is that of a deferred fragment whose non-null field failed: the fragment
        // is the boundary of the error, so what the object at the path has already is kept
        if (item.get("data") instanceof Map<?, ?> patchData) {
            Map<String, Object> target = navigateToMap(ensureDataMap(accumulated), path);
            if (target != null) {
                deepMergeMaps(target, (Map<String, Object>) patchData, 0);
            }
        } else if (item.get("items") instanceof List<?> items) {
            applyItems(ensureDataMap(accumulated), path, items);
        }
        appendErrors(accumulated, item.get(ERRORS));
        mergeExtensions(accumulated, item.get(EXTENSIONS));
    }

    private static Map<String, Object> toMap(JsonMapper jsonMapper, JsonNode node) {
        try {
            return Objects.requireNonNull(jsonMapper.readValueFromTree(node, MAP));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> ensureDataMap(Map<String, Object> accumulated) {
        Object existing = accumulated.get("data");
        if (existing instanceof Map<?, ?> map) {
            return (Map<String, Object>) map;
        }
        Map<String, Object> created = new LinkedHashMap<>();
        accumulated.put("data", created);
        return created;
    }

    @SuppressWarnings("unchecked")
    private static @Nullable Map<String, Object> navigateToMap(Map<String, Object> root, List<?> path) {
        Object current = root;
        for (Object segment : path) {
            if (segment instanceof String key && current instanceof Map<?, ?> map) {
                Map<String, Object> parent = (Map<String, Object>) map;
                current = parent.computeIfAbsent(key, ignored -> new LinkedHashMap<>());
            } else if (segment instanceof Number index && current instanceof List<?> list) {
                long idx = exactIndex(index);
                if (idx < 0 || idx >= list.size()) {
                    return null;
                }
                current = list.get((int) idx);
            } else {
                return null;
            }
        }
        return current instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    /**
     * Applies the items of a {@code @stream} payload. Its path ends with the index of the first
     * item in the list, which is the length of the list when no item was delivered twice; a path
     * without the index, of an older form, appends the items.
     *
     * @throws IllegalStateException if the index is past the end of the list
     */
    private static void applyItems(Map<String, Object> data, List<?> path, List<?> items) {
        if (!path.isEmpty() && path.get(path.size() - 1) instanceof Number index) {
            List<Object> list = navigateToList(data, path.subList(0, path.size() - 1));
            // checked before it is narrowed, so that a large index cannot wrap to one in the list
            long start = exactIndex(index);
            if (list == null || start < 0) {
                return;
            }
            if (start > list.size()) {
                // the items of a stream follow the items already delivered: an index past the end
                // of the list would leave a gap, which a service could make as large as it likes
                throw new IllegalStateException("The GraphQL service streamed items at index " + index
                    + " of a list of " + list.size() + " items, which would leave a gap in it");
            }
            for (int i = 0; i < items.size(); i++) {
                int position = (int) start + i;
                if (position < list.size()) {
                    list.set(position, items.get(i));
                } else {
                    list.add(items.get(i));
                }
            }
            return;
        }
        List<Object> list = navigateToList(data, path);
        if (list != null) {
            list.addAll(items);
        }
    }

    /**
     * The index a number of a path gives, checked before it is narrowed to an {@code int}.
     *
     * @return the index; one more than {@link Integer#MAX_VALUE} for a number too large for any list; or
     * -1 for a negative number or one that is not an integer
     */
    static long exactIndex(Number index) {
        if (index instanceof Integer || index instanceof Long || index instanceof Short || index instanceof Byte) {
            long value = index.longValue();
            return value < 0 ? -1 : Math.min(value, Integer.MAX_VALUE + 1L);
        }
        BigDecimal decimal;
        if (index instanceof BigInteger integer) {
            decimal = new BigDecimal(integer);
        } else if (index instanceof BigDecimal value) {
            decimal = value;
        } else {
            double value = index.doubleValue();
            if (!Double.isFinite(value)) {
                return -1;
            }
            decimal = BigDecimal.valueOf(value);
        }
        if (decimal.signum() <= 0) {
            return decimal.signum();
        }
        long integerDigits = (long) decimal.precision() - decimal.scale();
        if (integerDigits < 1) {
            // less than one
            return -1;
        }
        if (decimal.scale() < 0 && integerDigits > MAX_INDEX_DIGITS) {
            // an integer, as it ends with zeros that are not among its digits
            return Integer.MAX_VALUE + 1L;
        }
        try {
            BigInteger integer = decimal.toBigIntegerExact();
            return integer.bitLength() < Integer.SIZE ? integer.longValue() : Integer.MAX_VALUE + 1L;
        } catch (ArithmeticException e) {
            // not an integer
            return -1;
        }
    }

    @SuppressWarnings("unchecked")
    private static @Nullable List<Object> navigateToList(Map<String, Object> root, List<?> path) {
        Object current = root;
        for (int i = 0; i < path.size(); i++) {
            Object segment = path.get(i);
            boolean last = i == path.size() - 1;
            if (segment instanceof String key && current instanceof Map<?, ?> map) {
                Map<String, Object> parent = (Map<String, Object>) map;
                current = last ? parent.computeIfAbsent(key, ignored -> new ArrayList<>()) : parent.get(key);
            } else if (segment instanceof Number index && current instanceof List<?> list) {
                long idx = exactIndex(index);
                if (idx < 0 || idx >= list.size()) {
                    return null;
                }
                current = list.get((int) idx);
            } else {
                return null;
            }
        }
        return current instanceof List<?> list ? (List<Object>) list : null;
    }

    private static void deepMergeMaps(Map<String, Object> target, Map<String, Object> patch, int depth) {
        if (depth > MAX_MERGE_DEPTH) {
            throw new IllegalStateException("Incremental GraphQL response exceeded maximum nesting depth of " + MAX_MERGE_DEPTH);
        }
        patch.forEach((key, incoming) -> target.put(key, deepMerge(target.get(key), incoming, depth + 1)));
    }

    /**
     * @return the value of a field that two payloads give: the fields of both of an object, also of
     * the objects of a list, and otherwise the later one
     */
    @SuppressWarnings("unchecked")
    private static @Nullable Object deepMerge(@Nullable Object existing, @Nullable Object incoming, int depth) {
        if (depth > MAX_MERGE_DEPTH) {
            throw new IllegalStateException("Incremental GraphQL response exceeded maximum nesting depth of " + MAX_MERGE_DEPTH);
        }
        if (existing instanceof Map<?, ?> target && incoming instanceof Map<?, ?> patch) {
            deepMergeMaps((Map<String, Object>) target, (Map<String, Object>) patch, depth);
            return target;
        }
        if (existing instanceof List<?> target && incoming instanceof List<?> patch && target.size() == patch.size()) {
            for (int i = 0; i < patch.size(); i++) {
                ((List<Object>) target).set(i, deepMerge(target.get(i), patch.get(i), depth + 1));
            }
            return target;
        }
        return incoming;
    }

    @SuppressWarnings("unchecked")
    private static void appendErrors(Map<String, Object> accumulated, @Nullable Object errorsObj) {
        if (errorsObj instanceof List<?> incoming && !incoming.isEmpty()) {
            List<Object> target = (List<Object>) accumulated.computeIfAbsent(ERRORS, ignored -> new ArrayList<>());
            target.addAll(incoming);
        }
    }

    @SuppressWarnings("unchecked")
    private static void mergeExtensions(Map<String, Object> accumulated, @Nullable Object extensionsObj) {
        if (extensionsObj instanceof Map<?, ?> incoming && !incoming.isEmpty()) {
            Map<String, Object> target = (Map<String, Object>) accumulated.computeIfAbsent(EXTENSIONS, ignored -> new LinkedHashMap<>());
            target.putAll((Map<String, Object>) incoming);
        }
    }

    /**
     * @param response a response
     * @param cause    the exception of the client, or null
     * @return the exception that a response that is not a GraphQL response fails with
     */
    static HttpClientResponseException notGraphQL(HttpResponse<?> response, @Nullable Throwable cause) {
        return new HttpClientResponseException("The response is not a GraphQL response: " + response.getStatus().getCode()
                + " " + response.reason(), cause, response, null);
    }
}
