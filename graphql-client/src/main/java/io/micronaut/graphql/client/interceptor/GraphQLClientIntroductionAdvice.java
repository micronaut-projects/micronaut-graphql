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
import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.graphql.InputValue;
import io.micronaut.graphql.client.GraphQLClientConfiguration;
import io.micronaut.graphql.client.GraphQLClientException;
import io.micronaut.graphql.client.GraphQLClientHeaderProvider;
import io.micronaut.graphql.client.GraphQLClientObserver;
import io.micronaut.graphql.client.GraphQLResponse;
import io.micronaut.graphql.client.GraphQLResponseError;
import io.micronaut.graphql.client.GraphQLWsConnectionParams;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.transport.GraphQLClientRequest;
import io.micronaut.graphql.client.transport.HttpGraphQLClientTransport;
import io.micronaut.graphql.client.transport.SubscriptionBuffer;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.HttpClientRegistry;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import jakarta.annotation.PreDestroy;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Implements the methods of {@link GraphQLClient} interfaces: each sends the operation that the
 * GraphQL processor compiled into its {@link PreparedOperation}, with its arguments as
 * variables, and converts the response to its return type.
 *
 * @since 6.0.0
 */
@InterceptorBean(GraphQLClient.class)
@Internal
public final class GraphQLClientIntroductionAdvice implements MethodInterceptor<Object, Object>, AutoCloseable {

    private static final String KOTLIN_FLOW = "kotlinx.coroutines.flow.Flow";
    private static final String WEBSOCKET_CLIENT = "io.micronaut.websocket.WebSocketClient";
    private static final String SERDE_OBJECT_MAPPER = "io.micronaut.serde.ObjectMapper";
    private static final @Nullable Class<?> NETTY_EVENT_LOOP_THREAD = ClassUtils
        .forName("io.netty.util.concurrent.FastThreadLocalThread", GraphQLClientIntroductionAdvice.class.getClassLoader())
        .orElse(null);
    private static final Argument<Map<String, Object>> MAP = Argument.mapOf(String.class, Object.class);
    private static final String EXTENSIONS = "extensions";

    private final HttpClientRegistry<?> clientRegistry;
    private final JsonMapper jsonMapper;
    // writes the requests, with every property of their variables, and reads the responses
    private final JsonMapper requestMapper;
    private final ConversionService conversionService;
    private final GraphQLClientConfiguration configuration;
    private final BeanProvider<GraphQLWsConnectionParams> connectionParams;
    private final List<GraphQLClientHeaderProvider> headerProviders;
    private final CallObservers observers;
    private final Map<ExecutableMethod<?, ?>, Operation> operations = new ConcurrentHashMap<>();
    private final Map<ServiceKey, Service> services = new ConcurrentHashMap<>();

    /**
     * @param clientRegistry    gives the HTTP client of each service
     * @param jsonMapper        reads the responses
     * @param conversionService converts the results to the return types
     * @param configuration     the configuration of the clients
     * @param connectionParams  gives the payload of {@code connection_init} messages
     * @param headerProviders   optional beans supplying dynamic request headers
     * @param beanContext       gives the serialization configuration that the requests are written with
     * @param observers         optional beans told of each call
     */
    public GraphQLClientIntroductionAdvice(HttpClientRegistry<?> clientRegistry,
                                           JsonMapper jsonMapper,
                                           ConversionService conversionService,
                                           GraphQLClientConfiguration configuration,
                                           BeanProvider<GraphQLWsConnectionParams> connectionParams,
                                           List<GraphQLClientHeaderProvider> headerProviders,
                                           BeanContext beanContext,
                                           List<GraphQLClientObserver> observers) {
        this.clientRegistry = clientRegistry;
        this.jsonMapper = jsonMapper;
        // variables are sent as they were given: a null, an empty string or an empty list is a value
        this.requestMapper = ClassUtils.isPresent(SERDE_OBJECT_MAPPER, getClass().getClassLoader())
            ? SerdeVariables.requestMapper(jsonMapper, beanContext)
            : jsonMapper;
        this.conversionService = conversionService;
        this.configuration = configuration;
        this.connectionParams = connectionParams;
        this.headerProviders = List.copyOf(headerProviders);
        this.observers = new CallObservers(observers, this::errors);
    }

    /**
     * Runs ahead of the other introduction advices: {@code @GraphQLClient} is a {@code @Client},
     * which binds that of the HTTP client too, and this one never proceeds to it.
     */
    @Override
    public int getOrder() {
        return HIGHEST_PRECEDENCE;
    }

    @PreDestroy
    @Override
    public void close() {
        for (Service service : services.values()) {
            service.close();
        }
        services.clear();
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
            @Nullable Object[] arguments = context.getParameterValues();
            GraphQLClientRequest baseRequest = new GraphQLClientRequest(operation.document(),
                operation.sendName() ? operation.operationName() : null,
                variables(operation, arguments), Map.of());
            Map<String, String> staticHeaders = resolveCallHeaders(operation, arguments);
            Flux<JsonNode> responses = executeOperation(operation, baseRequest, staticHeaders);
            return switch (interceptedMethod.resultType()) {
                case PUBLISHER -> {
                    if (Publishers.isSingle(context.getReturnType().getType())) {
                        yield interceptedMethod.handleResult(
                            observedValue(operation, responses, interceptedMethod.returnTypeValue()));
                    }
                    Argument<?> type = interceptedMethod.returnTypeValue();
                    // the buffer is within what is observed, so that its overflow is a failure of the call
                    yield interceptedMethod.handleResult(observers.values(operation::call, operation.incremental(), responses, results -> {
                        Flux<Object> values = values(operation, results, type);
                        if (operation.subscription() && operation.transports().givesEventsAsSent()) {
                            // bound the buffered events where the subscriber's demand arrives, past any prefetch
                            values = SubscriptionBuffer.bound(values, configuration.getMaxBufferedEvents());
                        }
                        return values;
                    }));
                }
                case COMPLETION_STAGE -> interceptedMethod.handleResult(
                    observedValue(operation, responses, interceptedMethod.returnTypeValue()).toFuture());
                case SYNCHRONOUS -> {
                    assertNotEventLoop(operation.name());
                    Argument<?> returnType = context.getReturnType().asArgument();
                    yield observers.value(operation::call, operation.incremental(), responses, results -> {
                        Mono<Object> single = value(operation, results, returnType);
                        if (returnType.isPrimitive() && !returnType.isVoid()) {
                            // within what is observed, so that the call that throws this has failed
                            return single.switchIfEmpty(Mono.error(() -> new IllegalStateException("The GraphQL operation of "
                                + operation.name() + " gave null, which its primitive return type "
                                + returnType.getType().getName() + " cannot hold")));
                        }
                        return single;
                    }).block();
                }
            };
        } catch (Exception e) {
            return interceptedMethod.handleException(e);
        }
    }

    private Mono<Object> observedValue(Operation operation, Flux<JsonNode> responses, Argument<?> type) {
        return observers.value(operation::call, operation.incremental(), responses, results -> value(operation, results, type));
    }

    private Flux<JsonNode> executeOperation(Operation operation, GraphQLClientRequest request, Map<String, String> callHeaders) {
        String clientId = operation.transports().endpoint().id();
        if (operation.subscription() && operation.transports().givesEventsAsSent()) {
            // the headers are resolved each time the WebSocket connection is opened, a reconnection
            // after it dropped included, so that it does not reopen with stale credentials
            return Flux.from(operation.transports().service.subscribeOverWebSocket(request, () -> resolveAllHeaders(clientId, callHeaders)));
        }
        return resolveAllHeaders(clientId, callHeaders)
            .flatMapMany(resolvedHeaders -> {
                Consumer<MutableHttpRequest<?>> customizer = httpReq -> resolvedHeaders.forEach(httpReq::header);
                if (operation.subscription()) {
                    return operation.transports().subscribeOverHttp(request, customizer);
                }
                boolean useGet = "query".equals(operation.type())
                    && (operation.useGet() || configuration.isUseGetForQueries());
                Transports transports = operation.transports();
                Function<GraphQLClientRequest, Flux<JsonNode>> send = operation.defer()
                    ? sent -> transports.executeIncremental(sent, customizer, useGet)
                    : sent -> transports.execute(sent, customizer, useGet).flux();
                boolean persisted = configuration.isAutomaticPersistedQueries() && !operation.sha256().isEmpty()
                    && transports.takesPersistedQueries();
                return persisted ? sendPersisted(operation, request, null, send) : send.apply(request);
            });
    }

    /**
     * Sends the hash of the document in its place, and then what the service asks for if it did not
     * run the operation: the document with its hash, which registers it, or, of a service that does
     * not support persisted queries, the document alone.
     *
     * @param document the document to send with its hash, or null to send the hash only
     * @param send     sends a request
     */
    private static Flux<JsonNode> sendPersisted(Operation operation, GraphQLClientRequest request, @Nullable String document,
                                                Function<GraphQLClientRequest, Flux<JsonNode>> send) {
        GraphQLClientRequest persisted = new GraphQLClientRequest(document, request.operationName(), request.variables(),
            apqExtensions(request.extensions(), operation.sha256()));
        return send.apply(persisted).switchOnFirst((signal, responses) -> {
            PersistedQueryRefusal refusal = PersistedQueryRefusal.of(signal.get());
            if (refusal == PersistedQueryRefusal.NOT_SUPPORTED) {
                operation.transports().stopPersistedQueries();
                return send.apply(request);
            }
            if (refusal == PersistedQueryRefusal.NOT_FOUND && document == null) {
                return sendPersisted(operation, request, operation.document(), send);
            }
            return responses;
        });
    }

    private static Map<String, @Nullable Object> apqExtensions(Map<String, @Nullable Object> existing, String sha256) {
        Map<String, @Nullable Object> extensions = new LinkedHashMap<>(existing);
        extensions.put("persistedQuery", Map.of("version", 1, "sha256Hash", sha256));
        return extensions;
    }

    private Mono<Map<String, String>> resolveAllHeaders(String clientId, Map<String, String> staticHeaders) {
        if (headerProviders.isEmpty()) {
            return Mono.just(staticHeaders);
        }
        return Flux.fromIterable(headerProviders)
            .concatMap(provider -> headers(provider, clientId))
            .collectList()
            .map(maps -> {
                Map<String, String> merged = headers();
                for (Map<String, String> supplied : maps) {
                    if (supplied != null) {
                        supplied.forEach((name, value) -> putHeader(merged, name, value));
                    }
                }
                // Call-site / method / parameter headers override global header providers
                staticHeaders.forEach((name, value) -> putHeader(merged, name, value));
                return merged;
            });
    }

    /**
     * An error of a provider is given as an exception, as Reactor throws some, such as a
     * {@link LinkageError}, to the source rather than to the subscriber, which would wait forever.
     */
    private static Flux<Map<String, String>> headers(GraphQLClientHeaderProvider provider, String clientId) {
        try {
            return Flux.from(provider.headers(clientId)).onErrorMap(Error.class, e -> headersFailed(clientId, e));
        } catch (Error e) {
            throw headersFailed(clientId, e);
        }
    }

    private static IllegalStateException headersFailed(String clientId, Error error) {
        return new IllegalStateException("The headers of the GraphQL client of " + clientId + " cannot be resolved", error);
    }

    private static Map<String, String> resolveCallHeaders(Operation operation, @Nullable Object[] arguments) {
        Map<String, String> resolved = headers();
        operation.headers().forEach((name, value) -> putHeader(resolved, name, value));
        List<String> headerParams = operation.headerParameters();
        for (int i = 0; i < headerParams.size() && i < arguments.length; i++) {
            String headerName = headerParams.get(i);
            if (headerName.isEmpty()) {
                continue;
            }
            Object value = unwrapOptional(arguments[i]);
            if (value != null) {
                putHeader(resolved, headerName, String.valueOf(value));
            }
        }
        return resolved;
    }

    /**
     * @return headers whose names are compared ignoring case, as HTTP compares them
     */
    private static Map<String, String> headers() {
        return new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    }

    /**
     * Puts a header in place of one of the same name, whatever its case, with the name it is put with.
     */
    private static void putHeader(Map<String, String> headers, String name, String value) {
        if (hasControlChars(name) || hasControlChars(value)) {
            throw new IllegalArgumentException("Header name and value must not contain CR, LF, or NUL characters");
        }
        headers.remove(name);
        headers.put(name, value);
    }

    private static boolean hasControlChars(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0') {
                return true;
            }
        }
        return false;
    }

    private static void assertNotEventLoop(String operationName) {
        Thread current = Thread.currentThread();
        if (Schedulers.isInNonBlockingThread() || (NETTY_EVENT_LOOP_THREAD != null && NETTY_EVENT_LOOP_THREAD.isInstance(current))) {
            throw new IllegalStateException("Cannot execute synchronous blocking GraphQL client operation " + operationName
                + " on non-blocking event-loop thread " + current.getName()
                + ". Return a reactive type (Mono, Flux, Publisher, or CompletionStage) instead.");
        }
    }

    private Operation prepare(MethodInvocationContext<Object, Object> context) {
        Class<?> returned = context.getReturnType().getType();
        // without the converters of the Kotlin runtime, a Flow would be read as a value of the response
        if (KOTLIN_FLOW.equals(returned.getName()) && !conversionService.canConvert(Publisher.class, returned)) {
            throw new ConfigurationException("The method " + describe(context) + " returns a Kotlin Flow, which needs"
                + " io.micronaut.kotlin:micronaut-kotlin-runtime on the classpath. Add it, or return a Publisher");
        }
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
        String type = metadata.stringValue(PreparedOperation.class, "type").orElse("query");
        Map<String, String> headers = headers();
        for (String entry : metadata.stringValues(PreparedOperation.class, "headers")) {
            int sep = entry.indexOf('\0');
            if (sep > 0 && sep + 1 <= entry.length()) {
                putHeader(headers, entry.substring(0, sep), entry.substring(sep + 1));
            }
        }
        return new Operation(describe(context),
            metadata.stringValue(PreparedOperation.class, "document").orElseThrow(),
            operationName,
            metadata.booleanValue(PreparedOperation.class, "sendOperationName").orElse(true),
            type,
            "subscription".equals(type),
            List.of(metadata.stringValues(PreparedOperation.class, "variables")),
            Set.of(metadata.stringValues(PreparedOperation.class, "defaulted")),
            List.of(metadata.stringValues(PreparedOperation.class, "path")),
            metadata.booleanValue(PreparedOperation.class, "elements").orElse(false),
            metadata.stringValue(PreparedOperation.class, "sha256").orElse(""),
            metadata.booleanValue(PreparedOperation.class, "useGet").orElse(false),
            metadata.booleanValue(PreparedOperation.class, "defer").orElse(false),
            metadata.booleanValue(PreparedOperation.class, "streamsElements").orElse(false),
            Map.copyOf(headers),
            List.of(metadata.stringValues(PreparedOperation.class, "headerParameters")),
            transports(endpoint, metadata));
    }

    private Transports transports(Endpoint endpoint, AnnotationMetadata metadata) {
        // the registry gives one client per id, configuration and set of binding filter annotations
        HttpClient client = clientRegistry.getClient(metadata);
        ServiceKey serviceKey = new ServiceKey(endpoint, metadata.stringValue(Client.class, "configuration").orElse(""),
            metadata.stringValue(Client.class, "path").orElse(""), HttpVersionSelection.forClientAnnotation(metadata));
        return new Transports(services.computeIfAbsent(serviceKey, key -> new Service(endpoint, client)),
            new HttpGraphQLClientTransport(client, endpoint.path(), requestMapper,
                configuration.getMaxEventSize(), configuration.getSseIdleTimeout()));
    }

    private static @Nullable Object unwrapOptional(@Nullable Object value) {
        if (value instanceof InputValue<?> input) {
            return input.orElse(null);
        } else if (value instanceof Optional<?> optional) {
            return optional.orElse(null);
        } else if (value instanceof OptionalInt optional) {
            return optional.isPresent() ? optional.getAsInt() : null;
        } else if (value instanceof OptionalLong optional) {
            return optional.isPresent() ? optional.getAsLong() : null;
        } else if (value instanceof OptionalDouble optional) {
            return optional.isPresent() ? optional.getAsDouble() : null;
        }
        return value;
    }

    private static Map<String, @Nullable Object> variables(Operation operation, @Nullable Object[] arguments) {
        List<String> names = operation.variables();
        Map<String, @Nullable Object> variables = new OperationVariables();
        // a suspend function has a continuation as its last argument, which binds no variable
        for (int i = 0; i < names.size() && i < arguments.length; i++) {
            String name = names.get(i);
            if (name.isEmpty()) {
                continue;
            }
            if (arguments[i] instanceof InputValue<?> input) {
                if (input.isPresent()) {
                    // not unwrapped, so that a null or an empty value is sent whatever the inclusion of the JSON mapper
                    variables.put(name, input);
                }
                continue;
            }
            Object value = unwrapOptional(arguments[i]);
            if (value == null && operation.defaulted().contains(name)) {
                // the default value of the document applies
                continue;
            }
            variables.put(name, value);
        }
        return variables;
    }

    /**
     * The value of a method that returns one: of an operation with incremental delivery, that of the
     * response once its last payload is merged, rather than of the first snapshot, which lacks the
     * deferred fields and their errors.
     */
    private Mono<Object> value(Operation operation, Flux<JsonNode> responses, Argument<?> type) {
        Flux<JsonNode> results = operation.incremental() ? responses.takeLast(1) : responses;
        return results.<Object>concatMapIterable(response -> values(operation, response, type, 0)).next();
    }

    private Flux<Object> values(Operation operation, Flux<JsonNode> responses, Argument<?> type) {
        if (operation.incremental() && operation.elements()) {
            return incrementalElements(operation, responses, type);
        }
        return responses.concatMapIterable(response -> values(operation, response, type, 0));
    }

    /**
     * Gives each element of a list delivered incrementally once, although each snapshot has the
     * elements of the ones before: as it arrives, if it is complete then, or else with the last snapshot.
     */
    private Flux<Object> incrementalElements(Operation operation, Flux<JsonNode> responses, Argument<?> type) {
        return Flux.defer(() -> {
            AtomicInteger given = new AtomicInteger();
            AtomicReference<@Nullable JsonNode> last = new AtomicReference<>();
            return responses.<Object>concatMapIterable(response -> {
                JsonNode list = select(response.get("data"), operation.path());
                if (list == null || !list.isArray()) {
                    // without a schema the processor cannot tell a list from a single value, whose snapshots are given
                    return values(operation, response, type, 0);
                }
                if (operation.streamsElements()) {
                    return values(operation, response, type, given.getAndSet(list.size()));
                }
                last.set(response);
                return List.of();
            }).concatWith(Flux.defer(() -> {
                JsonNode response = last.get();
                return response == null ? Flux.empty() : Flux.fromIterable(values(operation, response, type, 0));
            }));
        });
    }

    /**
     * @param firstElement the index of the first element to give, if the value is a list whose elements the method returns
     */
    private List<Object> values(Operation operation, JsonNode response, Argument<?> type, int firstElement) {
        List<GraphQLResponseError> errors = errors(response.get("errors"));
        JsonNode data = response.get("data");
        if (type.getType() == GraphQLResponse.class) {
            Argument<?> dataType = type.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
            Object value = read(operation, select(data, operation.path()), dataType);
            return List.of(new GraphQLResponse<>(value, errors, extensions(response.get(EXTENSIONS))));
        }
        if (!errors.isEmpty()) {
            throw new GraphQLClientException(operation.name(), errors, data == null || !data.isObject() ? null : readMap(data));
        }
        if (type.isVoid() || type.getType() == Void.class) {
            return List.of();
        }
        JsonNode value = select(data, operation.path());
        // without a schema the processor cannot tell a list from a single value, which is then given as one
        if (operation.elements() && value != null && value.isArray()) {
            return elements(operation, value, type, firstElement);
        }
        Object converted = read(operation, value, type);
        return converted == null ? List.of() : List.of(converted);
    }

    private List<Object> elements(Operation operation, JsonNode list, Argument<?> type, int firstElement) {
        List<Object> elements = new ArrayList<>();
        int index = 0;
        for (JsonNode element : list.values()) {
            if (index++ < firstElement) {
                continue;
            }
            Object converted = read(operation, element, type);
            if (converted != null) {
                elements.add(converted);
            }
        }
        return elements;
    }

    private static @Nullable JsonNode select(@Nullable JsonNode data, List<String> path) {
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
            throw new UncheckedIOException(unreadable(operation, type), e);
        } catch (Error e) {
            // as an exception: Reactor throws some errors, such as a LinkageError, to the source
            // rather than to the subscriber, which would wait forever
            throw new IllegalStateException(unreadable(operation, type), e);
        }
    }

    /**
     * @return the message, which leaves out the value, the service's data
     */
    private static String unreadable(Operation operation, Argument<?> type) {
        return "The value at " + (operation.path().isEmpty() ? "data" : String.join(".", operation.path()))
            + " of the response of the GraphQL operation of " + operation.name() + " cannot be converted to "
            + type.getTypeString(false);
    }

    private Map<String, Object> extensions(@Nullable JsonNode extensions) {
        if (extensions == null || !extensions.isObject()) {
            return Map.of();
        }
        return readMap(extensions);
    }

    private List<GraphQLResponseError> errors(@Nullable JsonNode errors) {
        if (errors == null || !errors.isArray()) {
            return List.of();
        }
        List<GraphQLResponseError> list = new ArrayList<>(errors.size());
        for (JsonNode error : errors.values()) {
            if (error.isObject()) {
                list.add(error(error));
            }
        }
        return list;
    }

    private GraphQLResponseError error(JsonNode error) {
        JsonNode message = error.get("message");
        JsonNode extensions = error.get(EXTENSIONS);
        return new GraphQLResponseError(message != null && message.isString() ? message.getStringValue() : String.valueOf(message),
            locations(error.get("locations")), path(error.get("path")),
            extensions == null || !extensions.isObject() ? new HashMap<>() : readMap(extensions));
    }

    private static List<GraphQLResponseError.Location> locations(@Nullable JsonNode locations) {
        List<GraphQLResponseError.Location> list = new ArrayList<>();
        if (locations != null && locations.isArray()) {
            for (JsonNode location : locations.values()) {
                JsonNode line = location.get("line");
                JsonNode column = location.get("column");
                if (line != null && line.isNumber() && column != null && column.isNumber()) {
                    list.add(new GraphQLResponseError.Location(line.getIntValue(), column.getIntValue()));
                }
            }
        }
        return list;
    }

    private static @Nullable List<Object> path(@Nullable JsonNode path) {
        if (path == null || !path.isArray()) {
            return null;
        }
        List<Object> list = new ArrayList<>(path.size());
        for (JsonNode segment : path.values()) {
            list.add(segment.isNumber() ? (Object) segment.getIntValue() : segment.coerceStringValue());
        }
        return list;
    }

    private Map<String, Object> readMap(JsonNode object) {
        try {
            return Objects.requireNonNull(jsonMapper.readValueFromTree(object, MAP));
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
     * What the clients of an endpoint share, unless their HTTP clients are configured differently:
     * filters do not make a difference to it, as none applies to a WebSocket.
     *
     * @param endpoint      the endpoint
     * @param configuration the name of the configuration class of the client, or empty
     * @param basePath      the path of the {@code @Client} of the client, or empty
     * @param httpVersions  the HTTP versions that the {@code @Client} selects, or null
     */
    private record ServiceKey(Endpoint endpoint, String configuration, String basePath,
                              @Nullable HttpVersionSelection httpVersions) {
    }

    /**
     * The compiled operation of a method.
     *
     * @param name             method name for error messages
     * @param document         GraphQL document text
     * @param operationName    name of the operation in its document, or null if it is anonymous
     * @param sendName         whether the name is sent
     * @param type             operation type ({@code query}, {@code mutation}, {@code subscription})
     * @param subscription     whether the operation is a subscription
     * @param variables        variable names per parameter index
     * @param defaulted        variable names with default values
     * @param path             selection path keys
     * @param elements         whether multi-publisher unpacks list elements
     * @param sha256           SHA-256 hex digest of the document
     * @param useGet           whether HTTP GET was requested
     * @param defer            whether the document uses incremental delivery
     * @param streamsElements  whether the list elements are complete as they arrive
     * @param headers          static headers declared on client or method
     * @param headerParameters header names per parameter index
     * @param transports       transports for the target endpoint
     */
    private record Operation(String name,
                             String document,
                             @Nullable String operationName,
                             boolean sendName,
                             String type,
                             boolean subscription,
                             List<String> variables,
                             Set<String> defaulted,
                             List<String> path,
                             boolean elements,
                             String sha256,
                             boolean useGet,
                             boolean defer,
                             boolean streamsElements,
                             Map<String, String> headers,
                             List<String> headerParameters,
                             Transports transports) {

        /**
         * @return whether the responses are snapshots of one response, delivered incrementally
         */
        boolean incremental() {
            return defer && !subscription;
        }

        GraphQLClientObserver.Call call() {
            return new CallObservers.ClientCall(transports.endpoint().id(), operationName, type);
        }
    }

    /**
     * The transports of the operations of a client.
     */
    private static final class Transports {

        private final Service service;
        private final HttpGraphQLClientTransport http;

        Transports(Service service, HttpGraphQLClientTransport http) {
            this.service = service;
            this.http = http;
        }

        Endpoint endpoint() {
            return service.endpoint;
        }

        /**
         * @return whether subscriptions are given their events as the service sends them, rather
         * than as the subscriber requests them
         */
        boolean givesEventsAsSent() {
            return service.endpoint.subscriptionTransport() == GraphQLClient.SubscriptionTransport.WEBSOCKET;
        }

        /**
         * Records that the service answered that it does not support persisted queries, so that no
         * operation is sent to it by its hash any more.
         */
        void stopPersistedQueries() {
            service.persistedQueries = false;
        }

        /**
         * @return whether the service may support persisted queries, as it has not answered that it does not
         */
        boolean takesPersistedQueries() {
            return service.persistedQueries;
        }

        Mono<JsonNode> execute(GraphQLClientRequest request, Consumer<MutableHttpRequest<?>> customize, boolean useGet) {
            return http.execute(request, customize, useGet);
        }

        Flux<JsonNode> executeIncremental(GraphQLClientRequest request, Consumer<MutableHttpRequest<?>> customize, boolean useGet) {
            return http.executeIncremental(request, customize, useGet);
        }

        Publisher<JsonNode> subscribeOverHttp(GraphQLClientRequest request, Consumer<MutableHttpRequest<?>> customize) {
            return http.executeSubscription(request, customize);
        }
    }

    /**
     * What the clients of a service share: its WebSocket, and whether it takes persisted queries.
     */
    @SuppressWarnings("java:S3077") // volatile publishes the references; what they refer to is safe to share, or has its own lock
    private final class Service implements AutoCloseable {

        private final Endpoint endpoint;
        // that of the first client of the service: its WebSocket connections are opened with it
        private final HttpClient client;
        private final Object webSocketLock = new Object();
        private volatile @Nullable Object webSocket;
        private volatile boolean persistedQueries = true;
        private boolean closed;

        Service(Endpoint endpoint, HttpClient client) {
            this.endpoint = endpoint;
            this.client = client;
        }

        Publisher<JsonNode> subscribeOverWebSocket(GraphQLClientRequest request, Supplier<Mono<Map<String, String>>> headers) {
            Object transport = webSocket;
            if (transport == null) {
                if (!ClassUtils.isPresent(WEBSOCKET_CLIENT, getClass().getClassLoader())) {
                    return Flux.error(new ConfigurationException("Subscriptions over a WebSocket need the WebSocket client of the"
                        + " Netty HTTP client, micronaut-http-client. Add it, or set @GraphQLClient(subscriptionTransport = SSE)"));
                }
                // the first subscriptions create one transport, which they all share and close() reaches
                synchronized (webSocketLock) {
                    transport = webSocket;
                    if (transport == null) {
                        if (closed) {
                            return Flux.error(new IllegalStateException("The GraphQL client of " + endpoint.id() + " has been closed"));
                        }
                        transport = WebSockets.transport(client, endpoint.id(), endpoint.webSocketPath(), requestMapper,
                            configuration, connectionParams);
                        if (transport == null) {
                            return Flux.error(new ConfigurationException("The HTTP client of " + endpoint.id() + " cannot open"
                                + " WebSocket connections. Use the Netty HTTP client, micronaut-http-client, or set"
                                + " @GraphQLClient(subscriptionTransport = SSE)"));
                        }
                        webSocket = transport;
                    }
                }
            }
            return WebSockets.subscribe(transport, request, headers);
        }

        @Override
        public void close() {
            Object transport;
            synchronized (webSocketLock) {
                closed = true;
                transport = webSocket;
                webSocket = null;
            }
            if (transport != null) {
                WebSockets.close(transport);
            }
        }
    }
}
