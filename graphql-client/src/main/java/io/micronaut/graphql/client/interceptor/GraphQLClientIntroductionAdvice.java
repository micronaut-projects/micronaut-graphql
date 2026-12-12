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
package io.micronaut.graphql.client.interceptor;

import io.micronaut.aop.InterceptedMethod;
import io.micronaut.aop.InterceptorBean;
import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.client.GraphQLClientConfiguration;
import io.micronaut.graphql.client.GraphQLClientException;
import io.micronaut.graphql.client.GraphQLResponse;
import io.micronaut.graphql.client.GraphQLResponseError;
import io.micronaut.graphql.client.GraphQLWsConnectionParams;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.transport.GraphQLClientRequest;
import io.micronaut.graphql.client.transport.HttpGraphQLClientTransport;
import io.micronaut.graphql.client.transport.SubscriptionBuffer;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Implements the methods of {@link GraphQLClient} interfaces: each sends the operation that the
 * GraphQL processor compiled into its {@link PreparedOperation}, with its arguments as
 * variables, and converts the response to its return type.
 *
 * @since 6.0.0
 */
@InterceptorBean(GraphQLClient.class)
@Internal
public final class GraphQLClientIntroductionAdvice implements MethodInterceptor<Object, Object> {

    private static final String WEBSOCKET_CLIENT = "io.micronaut.websocket.WebSocketClient";
    private static final Argument<Map<String, Object>> MAP = Argument.mapOf(String.class, Object.class);

    private final HttpClientRegistry<?> clientRegistry;
    private final JsonMapper jsonMapper;
    private final ConversionService conversionService;
    private final GraphQLClientConfiguration configuration;
    private final BeanProvider<GraphQLWsConnectionParams> connectionParams;
    private final Map<ExecutableMethod<?, ?>, Operation> operations = new ConcurrentHashMap<>();
    private final Map<Endpoint, Transports> transports = new ConcurrentHashMap<>();

    /**
     * @param clientRegistry    gives the HTTP client of each service
     * @param jsonMapper        reads the responses
     * @param conversionService converts the results to the return types
     * @param configuration     the configuration of the clients
     * @param connectionParams  gives the payload of {@code connection_init} messages
     */
    public GraphQLClientIntroductionAdvice(HttpClientRegistry<?> clientRegistry,
                                           JsonMapper jsonMapper,
                                           ConversionService conversionService,
                                           GraphQLClientConfiguration configuration,
                                           BeanProvider<GraphQLWsConnectionParams> connectionParams) {
        this.clientRegistry = clientRegistry;
        this.jsonMapper = jsonMapper;
        this.conversionService = conversionService;
        this.configuration = configuration;
        this.connectionParams = connectionParams;
    }

    @Override
    public @Nullable Object intercept(MethodInvocationContext<Object, Object> context) {
        if (!context.hasAnnotation(PreparedOperation.class)) {
            if (context.getMethodName().equals("close") && context.getArguments().length == 0) {
                // the HTTP clients are the registry's to close
                return null;
            }
            throw new UnsupportedOperationException("The method " + describe(context) + " has no GraphQL operation that the"
                + " GraphQL processor compiled. Annotate it with @GraphQLOperation, and add micronaut-graphql-processor to the"
                + " annotation processors of the build");
        }
        Operation operation = operations.computeIfAbsent(context.getExecutableMethod(), method -> prepare(context));
        InterceptedMethod interceptedMethod = InterceptedMethod.of(context, conversionService);
        try {
            GraphQLClientRequest request = new GraphQLClientRequest(operation.document(), operation.operationName(),
                variables(operation, context.getParameterValues()), Map.of());
            Flux<JsonNode> responses = operation.subscription()
                ? Flux.defer(() -> operation.transports().subscribe(request))
                : Flux.from(Mono.defer(() -> operation.transports().execute(request)));
            return switch (interceptedMethod.resultType()) {
                case PUBLISHER -> {
                    Flux<Object> values = values(operation, responses, interceptedMethod.returnTypeValue());
                    if (operation.subscription() && operation.transports().givesEventsAsSent()) {
                        // bound the buffered events where the subscriber's demand arrives, past any prefetch
                        values = SubscriptionBuffer.bound(values, configuration.getMaxBufferedEvents());
                    }
                    yield interceptedMethod.handleResult(Publishers.isSingle(context.getReturnType().getType()) ? values.next() : values);
                }
                case COMPLETION_STAGE -> interceptedMethod.handleResult(
                    values(operation, responses, interceptedMethod.returnTypeValue()).next().toFuture());
                case SYNCHRONOUS -> {
                    Argument<?> returnType = context.getReturnType().asArgument();
                    Object value = values(operation, responses, returnType).next().block();
                    if (value == null && returnType.isPrimitive() && !returnType.isVoid()) {
                        throw new IllegalStateException("The GraphQL operation of " + operation.name()
                            + " gave null, which its primitive return type " + returnType.getType().getName() + " cannot hold");
                    }
                    yield value;
                }
            };
        } catch (Exception e) {
            return interceptedMethod.handleException(e);
        }
    }

    private Operation prepare(MethodInvocationContext<Object, Object> context) {
        AnnotationMetadata metadata = context.getAnnotationMetadata();
        String id = metadata.stringValue(GraphQLClient.class).filter(s -> !s.isBlank())
            .or(() -> metadata.stringValue(GraphQLClient.class, "id").filter(s -> !s.isBlank()))
            .orElseThrow(() -> new ConfigurationException("The @GraphQLClient of " + context.getDeclaringType().getName()
                + " needs the URL of the service, or its service id"));
        Endpoint endpoint = new Endpoint(id,
            metadata.stringValue(GraphQLClient.class, "path").orElse("/graphql"),
            metadata.stringValue(GraphQLClient.class, "webSocketPath").orElse("/graphql-ws"),
            metadata.enumValue(GraphQLClient.class, "subscriptionTransport", GraphQLClient.SubscriptionTransport.class)
                .orElse(GraphQLClient.SubscriptionTransport.WEBSOCKET));
        String operationName = metadata.stringValue(PreparedOperation.class, "operationName").filter(s -> !s.isEmpty()).orElse(null);
        return new Operation(describe(context),
            metadata.stringValue(PreparedOperation.class, "document").orElseThrow(),
            operationName,
            "subscription".equals(metadata.stringValue(PreparedOperation.class, "type").orElse("query")),
            metadata.stringValues(PreparedOperation.class, "variables"),
            Set.of(metadata.stringValues(PreparedOperation.class, "defaulted")),
            metadata.stringValues(PreparedOperation.class, "path"),
            metadata.booleanValue(PreparedOperation.class, "elements").orElse(false),
            transports.computeIfAbsent(endpoint, this::transports));
    }

    private Transports transports(Endpoint endpoint) {
        HttpClient client = clientRegistry.getClient(HttpVersionSelection.forClientAnnotation(AnnotationMetadata.EMPTY_METADATA),
            endpoint.id(), null);
        return new Transports(endpoint, client, new HttpGraphQLClientTransport(client, endpoint.path(), jsonMapper,
            configuration.getMaxEventSize()));
    }

    private static Map<String, @Nullable Object> variables(Operation operation, @Nullable Object[] arguments) {
        String[] names = operation.variables();
        Map<String, @Nullable Object> variables = new LinkedHashMap<>();
        // a suspend function has a continuation as its last argument, which binds no variable
        for (int i = 0; i < names.length && i < arguments.length; i++) {
            String name = names[i];
            if (name.isEmpty()) {
                continue;
            }
            Object value = arguments[i];
            if (value instanceof Optional<?> optional) {
                value = optional.orElse(null);
            } else if (value instanceof OptionalInt optional) {
                value = optional.isPresent() ? optional.getAsInt() : null;
            } else if (value instanceof OptionalLong optional) {
                value = optional.isPresent() ? optional.getAsLong() : null;
            } else if (value instanceof OptionalDouble optional) {
                value = optional.isPresent() ? optional.getAsDouble() : null;
            }
            if (value == null && operation.defaulted().contains(name)) {
                // the default value of the document applies
                continue;
            }
            variables.put(name, value);
        }
        return variables;
    }

    private Flux<Object> values(Operation operation, Flux<JsonNode> responses, Argument<?> type) {
        return responses.concatMapIterable(response -> values(operation, response, type));
    }

    private List<Object> values(Operation operation, JsonNode response, Argument<?> type) {
        List<GraphQLResponseError> errors = errors(response.get("errors"));
        JsonNode data = response.get("data");
        if (type.getType() == GraphQLResponse.class) {
            Argument<?> dataType = type.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
            Object value = read(operation, select(data, operation.path()), dataType);
            return List.of(new GraphQLResponse<>(value, errors, extensions(response.get("extensions"))));
        }
        if (!errors.isEmpty()) {
            throw new GraphQLClientException(operation.name(), errors, data == null || !data.isObject() ? null : readTree(data, MAP));
        }
        if (type.isVoid() || type.getType() == Void.class) {
            return List.of();
        }
        JsonNode value = select(data, operation.path());
        // without a schema the processor cannot tell a list from a single value, which is then given as one
        if (operation.elements() && value != null && value.isArray()) {
            List<Object> elements = new ArrayList<>();
            for (JsonNode element : value.values()) {
                Object converted = read(operation, element, type);
                if (converted != null) {
                    elements.add(converted);
                }
            }
            return elements;
        }
        Object converted = read(operation, value, type);
        return converted == null ? List.of() : List.of(converted);
    }

    private static @Nullable JsonNode select(@Nullable JsonNode data, String[] path) {
        JsonNode value = data;
        for (String key : path) {
            if (value == null || !value.isObject()) {
                return null;
            }
            value = value.get(key);
        }
        return value;
    }

    private @Nullable Object read(Operation operation, @Nullable JsonNode value, Argument<?> type) {
        if (type.getType() == Optional.class) {
            return Optional.ofNullable(read(operation, value, type.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT)));
        }
        if (value == null || value.isNull()) {
            return null;
        }
        if (type.getType() == JsonNode.class) {
            return value;
        }
        try {
            return jsonMapper.readValueFromTree(value, type);
        } catch (IOException e) {
            // the value is the service's data, which is left out of the message
            throw new UncheckedIOException("The value at " + (operation.path().length == 0 ? "data" : String.join(".", operation.path()))
                + " of the response of the GraphQL operation of " + operation.name() + " cannot be converted to "
                + type.getTypeString(false), e);
        }
    }

    private Map<String, Object> extensions(@Nullable JsonNode extensions) {
        if (extensions == null || !extensions.isObject()) {
            return Map.of();
        }
        return readTree(extensions, MAP);
    }

    private List<GraphQLResponseError> errors(@Nullable JsonNode errors) {
        if (errors == null || !errors.isArray()) {
            return List.of();
        }
        List<GraphQLResponseError> list = new ArrayList<>(errors.size());
        for (JsonNode error : errors.values()) {
            if (!error.isObject()) {
                continue;
            }
            JsonNode message = error.get("message");
            List<GraphQLResponseError.Location> locations = new ArrayList<>();
            JsonNode locationsNode = error.get("locations");
            if (locationsNode != null && locationsNode.isArray()) {
                for (JsonNode location : locationsNode.values()) {
                    JsonNode line = location.get("line");
                    JsonNode column = location.get("column");
                    if (line != null && line.isNumber() && column != null && column.isNumber()) {
                        locations.add(new GraphQLResponseError.Location(line.getIntValue(), column.getIntValue()));
                    }
                }
            }
            List<Object> path = null;
            JsonNode pathNode = error.get("path");
            if (pathNode != null && pathNode.isArray()) {
                path = new ArrayList<>(pathNode.size());
                for (JsonNode segment : pathNode.values()) {
                    path.add(segment.isNumber() ? (Object) segment.getIntValue() : segment.coerceStringValue());
                }
            }
            JsonNode extensions = error.get("extensions");
            list.add(new GraphQLResponseError(message != null && message.isString() ? message.getStringValue() : String.valueOf(message),
                locations, path, extensions == null || !extensions.isObject() ? new HashMap<>() : readTree(extensions, MAP)));
        }
        return list;
    }

    private <T> T readTree(JsonNode node, Argument<T> type) {
        try {
            return jsonMapper.readValueFromTree(node, type);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String describe(MethodInvocationContext<?, ?> context) {
        return context.getDeclaringType().getSimpleName() + "." + context.getMethodName();
    }

    /**
     * The service a client sends its operations to.
     *
     * @param id                    the URL or the service id
     * @param path                  the path of the GraphQL endpoint
     * @param webSocketPath         the path of the WebSocket endpoint
     * @param subscriptionTransport how subscriptions are run
     */
    private record Endpoint(String id, String path, String webSocketPath, GraphQLClient.SubscriptionTransport subscriptionTransport) {
    }

    /**
     * The compiled operation of a method.
     *
     * @param name          the method, for messages
     * @param document      the document
     * @param operationName the operation to run, or null
     * @param subscription  whether it is a subscription
     * @param variables     the variable each parameter binds, or an empty string
     * @param defaulted     the variables with a default value
     * @param path          the response keys of the value that the method returns
     * @param elements      whether the method returns the elements of a list
     * @param transports    the transports of the service
     */
    private record Operation(String name,
                             String document,
                             @Nullable String operationName,
                             boolean subscription,
                             String[] variables,
                             Set<String> defaulted,
                             String[] path,
                             boolean elements,
                             Transports transports) {
    }

    /**
     * The transports of a service.
     */
    private final class Transports {

        private final Endpoint endpoint;
        private final HttpClient client;
        private final HttpGraphQLClientTransport http;
        private volatile @Nullable Object webSocket;

        Transports(Endpoint endpoint, HttpClient client, HttpGraphQLClientTransport http) {
            this.endpoint = endpoint;
            this.client = client;
            this.http = http;
        }

        /**
         * @return whether subscriptions are given their events as the service sends them, rather
         * than as the subscriber requests them
         */
        boolean givesEventsAsSent() {
            return endpoint.subscriptionTransport() == GraphQLClient.SubscriptionTransport.WEBSOCKET;
        }

        Mono<JsonNode> execute(GraphQLClientRequest request) {
            return http.execute(request);
        }

        Publisher<JsonNode> subscribe(GraphQLClientRequest request) {
            if (endpoint.subscriptionTransport() == GraphQLClient.SubscriptionTransport.SSE) {
                return http.executeSubscription(request);
            }
            Object transport = webSocket;
            if (transport == null) {
                if (!ClassUtils.isPresent(WEBSOCKET_CLIENT, getClass().getClassLoader())) {
                    return Flux.error(new ConfigurationException("Subscriptions over a WebSocket need the WebSocket client of the"
                        + " Netty HTTP client, micronaut-http-client. Add it, or set @GraphQLClient(subscriptionTransport = SSE)"));
                }
                transport = WebSockets.transport(client, endpoint.id(), endpoint.webSocketPath(), jsonMapper, configuration,
                    connectionParams);
                if (transport == null) {
                    return Flux.error(new ConfigurationException("The HTTP client of " + endpoint.id() + " cannot open WebSocket"
                        + " connections. Use the Netty HTTP client, micronaut-http-client, or set"
                        + " @GraphQLClient(subscriptionTransport = SSE)"));
                }
                webSocket = transport;
            }
            return WebSockets.subscribe(transport, request);
        }
    }
}
