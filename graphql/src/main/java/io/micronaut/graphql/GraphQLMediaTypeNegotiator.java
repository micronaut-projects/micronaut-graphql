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
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpResponse;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Map;

import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE;
import static io.micronaut.http.MediaType.APPLICATION_JSON_TYPE;

/**
 * Negotiates GraphQL over HTTP response media types and sets {@code Vary: Accept}.
 *
 * @since 6.0.0
 */
@Internal
final class GraphQLMediaTypeNegotiator {

    /**
     * The specificity of {@code *}{@code /*}. The levels are apart by more than the parameters of
     * a range can add, so that parameters rank the ranges of one level only.
     */
    private static final int ANY = 0;

    /**
     * The specificity of a range that names the type, such as {@code application/*}.
     */
    private static final int TYPE = 1000;

    /**
     * The specificity of a range that names the media type.
     */
    private static final int NAMED = 2000;

    private GraphQLMediaTypeNegotiator() {
    }

    /**
     * Picks the response media type from the {@code Accept} header: the one the client prefers,
     * {@code application/graphql-response+json} on a tie or without the header, and {@code null}
     * when the client accepts neither.
     */
    static @Nullable MediaType negotiate(HttpRequest<?> httpRequest) {
        return negotiate(httpRequest, false);
    }

    /**
     * Picks the response media type from the {@code Accept} header, as {@link #negotiate(HttpRequest)}
     * does, except that with legacy status codes a client that sends no {@code Accept} header, or
     * that accepts both media types equally without naming {@code application/graphql-response+json},
     * such as with {@code *}{@code /*}, gets {@code application/json}, as before 6.0.
     *
     * @param httpRequest       the request
     * @param legacyStatusCodes whether legacy status codes are configured
     * @return the response media type, or {@code null} when the client accepts neither
     */
    static @Nullable MediaType negotiate(HttpRequest<?> httpRequest, boolean legacyStatusCodes) {
        Collection<MediaType> accept;
        try {
            accept = httpRequest.accept();
        } catch (IllegalArgumentException e) {
            throw new GraphQLRequestException(HttpStatus.BAD_REQUEST, "Invalid Accept header");
        }
        if (accept.isEmpty()) {
            return legacyStatusCodes ? APPLICATION_JSON_TYPE : APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE;
        }
        BigDecimal graphQLResponse = quality(accept, APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE);
        BigDecimal json = quality(accept, APPLICATION_JSON_TYPE);
        if (graphQLResponse.signum() <= 0 && json.signum() <= 0) {
            return null;
        }
        int preference = json.compareTo(graphQLResponse);
        if (preference > 0 || (preference == 0 && legacyStatusCodes && !names(accept, APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE))) {
            return APPLICATION_JSON_TYPE;
        }
        return APPLICATION_GRAPHQL_RESPONSE_JSON_TYPE;
    }

    /**
     * @return whether the client names the media type itself, rather than accepting it with a wildcard
     */
    private static boolean names(Collection<MediaType> accept, MediaType type) {
        for (MediaType range : accept) {
            if (specificity(range, type) >= NAMED) {
                return true;
            }
        }
        return false;
    }

    /**
     * The quality the client gives a media type: that of the most specific range that matches it.
     */
    static BigDecimal quality(Collection<MediaType> accept, MediaType type) {
        return quality(accept, type, ANY);
    }

    /**
     * The quality the client gives a media type that it names itself, rather than with a wildcard:
     * that of the most specific range that names it and matches it, or zero if there is none.
     */
    static BigDecimal namedQuality(Collection<MediaType> accept, MediaType type) {
        return quality(accept, type, NAMED);
    }

    private static BigDecimal quality(Collection<MediaType> accept, MediaType type, int leastSpecific) {
        BigDecimal quality = BigDecimal.ZERO;
        int specificity = -1;
        for (MediaType range : accept) {
            int rangeSpecificity = specificity(range, type);
            if (rangeSpecificity < leastSpecific) {
                continue;
            }
            BigDecimal rangeQuality = parseQuality(range);
            if (rangeSpecificity > specificity || (rangeSpecificity == specificity && rangeQuality.compareTo(quality) > 0)) {
                specificity = rangeSpecificity;
                quality = rangeQuality;
            }
        }
        return quality;
    }

    /**
     * How specifically a media range matches a media type: by its name, its type alone, or as
     * {@code *}{@code /*}, and among the ranges of each of these, by how many parameters it has. A range whose parameters are not those of
     * the response, such as another charset than the UTF-8 that every response has, does not match.
     *
     * @return the specificity, or a negative number if the range does not match
     */
    static int specificity(MediaType range, MediaType type) {
        int parameters = 0;
        for (Map.Entry<CharSequence, String> parameter : range.getParametersMap().entrySet()) {
            String name = parameter.getKey().toString();
            if (name.equalsIgnoreCase(MediaType.Q_PARAMETER)) {
                continue;
            }
            if (!matches(name, unquote(parameter.getValue()), type)) {
                return -1;
            }
            parameters = Math.min(parameters + 1, TYPE - 1);
        }
        if (range.getName().equalsIgnoreCase(type.getName())) {
            return NAMED + parameters;
        }
        if (range.getType().equalsIgnoreCase(type.getType()) && "*".equals(range.getSubtype())) {
            return TYPE + parameters;
        }
        if ("*".equals(range.getType()) && "*".equals(range.getSubtype())) {
            return ANY + parameters;
        }
        return -1;
    }

    private static boolean matches(String name, String value, MediaType type) {
        if (name.equalsIgnoreCase(MediaType.CHARSET_PARAMETER)) {
            try {
                return StandardCharsets.UTF_8.equals(Charset.forName(value));
            } catch (IllegalArgumentException e) {
                return false;
            }
        }
        for (Map.Entry<CharSequence, String> parameter : type.getParametersMap().entrySet()) {
            if (name.equalsIgnoreCase(parameter.getKey().toString())) {
                return value.equalsIgnoreCase(unquote(parameter.getValue()));
            }
        }
        return false;
    }

    private static String unquote(String value) {
        String trimmed = value.trim();
        return trimmed.length() > 1 && trimmed.startsWith("\"") && trimmed.endsWith("\"")
                ? trimmed.substring(1, trimmed.length() - 1) : trimmed;
    }

    static BigDecimal parseQuality(MediaType range) {
        try {
            return range.getQualityAsNumber();
        } catch (NumberFormatException e) {
            throw new GraphQLRequestException(HttpStatus.BAD_REQUEST, "Invalid Accept header quality parameter");
        }
    }

    /**
     * Declares that the response depends on the {@code Accept} header, which picks its media type,
     * so that a cache does not serve one representation to a client that asked for the other. The
     * {@code Vary} values already on the response are kept.
     */
    static MutableHttpResponse<byte[]> varyByAccept(MutableHttpResponse<byte[]> httpResponse) {
        for (String value : httpResponse.getHeaders().getAll(HttpHeaders.VARY)) {
            for (String field : value.split(",")) {
                String name = field.trim();
                if (name.equals("*") || name.equalsIgnoreCase(HttpHeaders.ACCEPT)) {
                    return httpResponse;
                }
            }
        }
        httpResponse.getHeaders().add(HttpHeaders.VARY, HttpHeaders.ACCEPT);
        return httpResponse;
    }
}
