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

import io.micronaut.context.BeanProvider;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.Internal;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.server.HttpServerConfiguration;
import io.micronaut.http.server.exceptions.response.Error;
import io.micronaut.http.server.exceptions.response.ErrorContext;
import io.micronaut.http.server.exceptions.response.ErrorResponseProcessor;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.micronaut.graphql.GraphQLMediaType.APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8;

/**
 * Makes the error responses that Micronaut builds for a request to the GraphQL endpoint
 * GraphQL-shaped, {@code {"errors":[...]}} with the {@code application/graphql-response+json} media
 * type, keeping their status and headers: a body over the maximum request size, a method the
 * endpoint does not handle, an exception that a filter or the endpoint throws. Error responses to
 * other routes are left to the {@link ErrorResponseProcessor} of the application.
 *
 * @since 6.0.0
 */
@Internal
@Singleton
@RequiresGraphQL
final class GraphQLErrorResponseProcessorListener implements BeanCreatedEventListener<ErrorResponseProcessor<?>> {

    private static final Logger LOG = LoggerFactory.getLogger(GraphQLErrorResponseProcessorListener.class);

    private final GraphQLConfiguration configuration;
    private final BeanProvider<GraphQLJsonSerializer> graphQLJsonSerializer;
    private final BeanProvider<GraphQLExecutionConfiguration> executionConfiguration;
    private final BeanProvider<HttpServerConfiguration> serverConfiguration;

    GraphQLErrorResponseProcessorListener(GraphQLConfiguration configuration,
                                          BeanProvider<GraphQLJsonSerializer> graphQLJsonSerializer,
                                          BeanProvider<GraphQLExecutionConfiguration> executionConfiguration,
                                          BeanProvider<HttpServerConfiguration> serverConfiguration) {
        this.configuration = configuration;
        this.graphQLJsonSerializer = graphQLJsonSerializer;
        this.executionConfiguration = executionConfiguration;
        this.serverConfiguration = serverConfiguration;
    }

    @Override
    public ErrorResponseProcessor<?> onCreated(BeanCreatedEvent<ErrorResponseProcessor<?>> event) {
        return new GraphQLErrorResponseProcessor(event.getBean());
    }

    /**
     * @return whether the request is to the GraphQL endpoint
     */
    private boolean isGraphQLRequest(HttpRequest<?> request) {
        String path = withoutTrailingSlash(request.getPath());
        String graphQLPath = withoutTrailingSlash(GraphQLConfiguration.withLeadingSlash(configuration.getPath()));
        if (path.equals(graphQLPath)) {
            return true;
        }
        String contextPath = serverConfiguration.isPresent() ? serverConfiguration.get().getContextPath() : null;
        return contextPath != null
                && path.equals(withoutTrailingSlash(GraphQLConfiguration.withLeadingSlash(contextPath)) + graphQLPath);
    }

    private static String withoutTrailingSlash(@Nullable String path) {
        if (path == null) {
            return "";
        }
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    private Map<String, Object> errors(ErrorContext errorContext, MutableHttpResponse<?> response) {
        List<Map<String, Object>> errors = new ArrayList<>();
        if (response.code() == HttpStatus.INTERNAL_SERVER_ERROR.getCode()) {
            // the message of an unexpected exception is not reported, as for one thrown by a data fetcher
            errors.add(Map.of("message", executionConfiguration.get().getErrors().getDefaultMessage()));
        } else {
            for (Error error : errorContext.getErrors()) {
                String message = error.getMessage();
                if (message != null && !message.isBlank()) {
                    errors.add(Map.of("message", message));
                }
            }
            if (errors.isEmpty()) {
                errors.add(Map.of("message", response.reason()));
            }
        }
        return Map.of("errors", errors);
    }

    /**
     * Builds the GraphQL-shaped error response to a request to the GraphQL endpoint, and leaves any
     * other to the processor it decorates.
     */
    private final class GraphQLErrorResponseProcessor implements ErrorResponseProcessor<Object> {

        private final ErrorResponseProcessor<?> delegate;

        GraphQLErrorResponseProcessor(ErrorResponseProcessor<?> delegate) {
            this.delegate = delegate;
        }

        @SuppressWarnings("unchecked")
        @Override
        public MutableHttpResponse<Object> processResponse(ErrorContext errorContext, MutableHttpResponse<?> baseResponse) {
            HttpRequest<?> request = errorContext.getRequest();
            if (request.getMethod() == HttpMethod.HEAD || !isGraphQLRequest(request)) {
                return (MutableHttpResponse<Object>) delegate.processResponse(errorContext, baseResponse);
            }
            byte[] body;
            try {
                body = graphQLJsonSerializer.get().serializeToBytes(errors(errorContext, baseResponse));
            } catch (RuntimeException e) {
                LOG.error("Error serializing a GraphQL error response: {}", e.getMessage(), e);
                return (MutableHttpResponse<Object>) delegate.processResponse(errorContext, baseResponse);
            }
            MutableHttpResponse<byte[]> response = (MutableHttpResponse<byte[]>) baseResponse;
            return (MutableHttpResponse<Object>) (MutableHttpResponse<?>) GraphQLMediaTypeNegotiator.varyByAccept(response)
                    .contentType(APPLICATION_GRAPHQL_RESPONSE_JSON_UTF8)
                    .body(body);
        }
    }
}
