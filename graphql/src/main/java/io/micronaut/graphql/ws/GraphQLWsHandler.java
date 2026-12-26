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
package io.micronaut.graphql.ws;

import graphql.ExecutionResult;
import io.micronaut.graphql.GraphQLConfiguration;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.codec.CodecException;
import io.micronaut.scheduling.ScheduledExecutorTaskScheduler;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.annotation.OnClose;
import io.micronaut.websocket.annotation.OnError;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.OnOpen;
import io.micronaut.websocket.annotation.ServerWebSocket;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WebSocket request handler for the graphql-ws protocol. Supports the 'graphql-transport-ws' WebSocket sub-protocol.
 *
 * <p>The handler is a singleton shared by every connection, so all protocol state lives in the
 * {@link WebSocketSession}: operation ids are scoped to their connection, and closing a connection
 * cancels its operations.</p>
 *
 * <p>Micronaut does not read the next frame of a connection until the publisher an
 * {@link OnMessage} method returns has completed. Operations are therefore subscribed to here and
 * tracked per session, and {@link #onMessage(Message, WebSocketSession)} returns at once, so that
 * {@code complete}, {@code ping} and further {@code subscribe} messages are handled while an
 * operation runs.</p>
 *
 * @author Jeremy Grelle
 * @since 4.0
 */
@ServerWebSocket(
    value = "${" + GraphQLConfiguration.PREFIX + "." + GraphQLWsConfiguration.PATH_CONFIG + ":" + GraphQLWsConfiguration.DEFAULT_PATH + "}",
    subprotocols = "graphql-transport-ws"
)
@Requires(property = GraphQLWsConfiguration.ENABLED_CONFIG, value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
public class GraphQLWsHandler {

    static final String HTTP_REQUEST_KEY = "httpRequest";

    static final String STATE_KEY = "graphqlWsState";

    private static final Logger LOG = LoggerFactory.getLogger(GraphQLWsHandler.class);

    private static final String INTERNAL_ERROR_MESSAGE = "Internal server error";

    private final ScheduledExecutorTaskScheduler scheduler;

    private final GraphQLExecutor executor;

    private final GraphQLWsConfiguration configuration;

    /**
     * Constructor for the graphql-ws WebSocket handler.
     *
     * @param scheduler The task scheduler for handling connection initialisation timeouts.
     * @param executor The executor of GraphQL operations.
     * @param configuration The configuration of the graphql-ws support.
     */
    public GraphQLWsHandler(ScheduledExecutorTaskScheduler scheduler, GraphQLExecutor executor, GraphQLWsConfiguration configuration) {
        this.scheduler = scheduler;
        this.executor = executor;
        this.configuration = configuration;
    }

    /**
     * Called when the connection is opened. We store the original request, since interceptors and
     * data fetchers may need it.
     *
     * @param session WebSocketSession
     * @param request HttpRequest
     */
    @OnOpen
    @SuppressWarnings("rawtypes")
    public void onOpen(WebSocketSession session, HttpRequest request) {
        session.put(HTTP_REQUEST_KEY, request);
        SessionState state = new SessionState();
        session.put(STATE_KEY, state);
        scheduler.schedule(configuration.getConnectionInitWaitTimeout(), () -> {
            if (!state.initialised.get() && session.isOpen()) {
                session.close(new CloseReason(4408, "Connection initialisation timeout."));
            }
        });
        if (LOG.isTraceEnabled()) {
            LOG.trace("Opened websocket connection with id {}", session.getId());
        }
    }

    /**
     * Called on every message received from the client. The returned publisher completes once the
     * message is handled, not when an operation it started finishes.
     *
     * @param message Message received from a client
     * @param session WebSocketSession
     * @return {@code Publisher<Message>}
     */
    @OnMessage
    public Publisher<Message> onMessage(
        Message message,
        WebSocketSession session) {
        SessionState state = session.get(STATE_KEY, SessionState.class).orElse(null);
        if (state == null) {
            return Mono.error(new IllegalStateException("The graphql-ws state of the WebSocket connection could not be retrieved."));
        }
        if (message instanceof ConnectionInitMessage) {
            if (LOG.isTraceEnabled()) {
                LOG.trace("Received connection initialisation request for session id {}", session.getId());
            }
            return state.initialised.compareAndSet(false, true) ? session.send(new ConnectionAckMessage()) : tooManyInitialisationRequests(session);
        } else if (message instanceof PingMessage) {
            if (LOG.isTraceEnabled()) {
                LOG.trace("Received a ping message for session id {}", session.getId());
            }
            return session.send(new PongMessage());
        } else if (message instanceof SubscribeMessage m) {
            if (LOG.isTraceEnabled()) {
                LOG.trace("Received subscription message for session id {}", session.getId());
            }
            if (!state.initialised.get()) {
                return unauthorized(session);
            }
            // the operation outlives the returned publisher, so it is started with the context
            // of the framework's subscriber, such as the originating request
            return Mono.deferContextual(context -> subscribe(m, session, state, context));
        } else if (message instanceof CompleteMessage m) {
            if (LOG.isTraceEnabled()) {
                LOG.trace("Received complete message for session id {}", session.getId());
            }
            Disposable operation = state.operations.remove(m.getId());
            if (operation != null) {
                // cancels the operation at once; the protocol sends no complete back
                operation.dispose();
            }
        }
        return Mono.empty();
    }

    @SuppressWarnings({"rawtypes"})
    private Mono<Message> subscribe(SubscribeMessage subscribeMessage, WebSocketSession session, SessionState state, ContextView context) {
        String id = subscribeMessage.getId();
        HttpRequest request = session.get(HTTP_REQUEST_KEY, HttpRequest.class).orElse(null);
        if (request == null) {
            return Mono.error(new IllegalStateException("The HTTP request from the original WebSocket connection could not be retrieved."));
        }
        Disposable.Swap operation = Disposables.swap();
        if (state.operations.putIfAbsent(id, operation) != null) {
            return subscriberAlreadyExists(id, session);
        }
        SubscribeMessage.SubscribePayload payload = subscribeMessage.getSubscribePayload();
        GraphQLRequest graphQLRequest = GraphQLRequest.builder(payload.getQuery())
            .operationName(payload.getOperationName())
            .variables(payload.getVariables())
            .extensions(payload.getExtensions())
            .locale(((HttpRequest<?>) request).getLocale().orElse(null))
            .httpRequest(request)
            .transport(GraphQLRequest.Transport.WEBSOCKET)
            .build();

        AtomicBoolean failed = new AtomicBoolean();
        // deferred, so that an exception thrown by execute itself ends the operation with an error;
        // disposing the operation cancels the execution
        Flux<Message> messages = Mono.fromCompletionStage(() -> executor.execute(graphQLRequest))
            .flatMapMany(GraphQLWsHandler::results)
            .map(executionResult -> toMessage(id, executionResult))
            .onErrorResume(e -> {
                LOG.error("Error executing graphql-ws operation {} for session id {}: {}", id, session.getId(), e.getMessage(), e);
                return Mono.just(new ErrorMessage(id, List.of(Map.of("message", INTERNAL_ERROR_MESSAGE))));
            })
            // an error message ends the operation, without a complete message
            .takeUntil(ErrorMessage.class::isInstance)
            .doOnNext(m -> {
                if (m instanceof ErrorMessage) {
                    failed.set(true);
                }
            })
            .concatWith(Mono.fromSupplier(() -> failed.get() ? null : new CompleteMessage(id)));

        Flux<Message> sends = messages
            .concatMap(session::send)
            // the error message is part of the operation, so that its id is released only once
            // the client has been told, and a new operation with the id cannot receive it
            .onErrorResume(e -> sendFailed(id, session, e))
            .doFinally(signal -> state.operations.remove(id, operation))
            .contextWrite(context);
        // the subscriber can be cancelled before it is subscribed: subscribing can execute the
        // operation and send its results before it returns, while the client completes the
        // operation or the connection closes
        OperationSubscriber subscriber = new OperationSubscriber(id, session.getId());
        if (operation.update(subscriber)) {
            sends.subscribe(subscriber);
        }
        return Mono.empty();
    }

    /**
     * A message of the operation could not be sent, for example because a result could not be
     * encoded. The operation has ended, so the client is told with an {@code error} message, or,
     * if that cannot be sent either, by closing the connection.
     */
    private static Mono<Message> sendFailed(String id, WebSocketSession session, Throwable e) {
        if (!session.isOpen()) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Could not send graphql-ws operation {} to closed session id {}: {}", id, session.getId(), e.getMessage());
            }
            return Mono.empty();
        }
        LOG.error("Error sending graphql-ws operation {} for session id {}: {}", id, session.getId(), e.getMessage(), e);
        Message errorMessage = new ErrorMessage(id, List.of(Map.of("message", INTERNAL_ERROR_MESSAGE)));
        return Mono.from(session.send(errorMessage))
            .onErrorResume(sendError -> {
                if (session.isOpen()) {
                    session.close(new CloseReason(4500, INTERNAL_ERROR_MESSAGE + "."));
                }
                return Mono.empty();
            });
    }

    private static Flux<ExecutionResult> results(ExecutionResult executionResult) {
        if (executionResult.isDataPresent() && executionResult.getData() instanceof Publisher<?> p) {
            // a subscription: one execution result per event
            return Flux.from(p).map(o -> {
                if (o instanceof ExecutionResult publishedExecutionResult) {
                    return publishedExecutionResult;
                }
                throw new IllegalArgumentException("Subscription data is an invalid type " + o.getClass().getName() + "- expected to be an ExecutionResult");
            });
        }
        return Flux.just(executionResult);
    }

    /**
     * A result with data, even with field errors in it, is a {@code next} message. A result
     * without data is a request error, such as a document that does not validate, and is an
     * {@code error} message.
     */
    private static Message toMessage(String id, ExecutionResult executionResult) {
        if (executionResult.isDataPresent() || executionResult.getErrors().isEmpty()) {
            return new NextMessage(id, executionResult);
        }
        return ErrorMessage.of(id, executionResult.getErrors());
    }

    private Mono<Message> unauthorized(WebSocketSession session) {
        session.close(new CloseReason(4401, "Unauthorized."));
        return Mono.empty();
    }

    private Publisher<Message> tooManyInitialisationRequests(WebSocketSession session) {
        session.close(new CloseReason(4429, "Too many initialisation requests."));
        return Mono.empty();
    }

    private Mono<Message> subscriberAlreadyExists(String id, WebSocketSession session) {
        session.close(new CloseReason(4409, "Subscriber for " + id + " already exists."));
        return Mono.empty();
    }

    /**
     * Called when the connection is closed. Cancels the operations of the connection.
     *
     * @param session WebSocketSession
     * @param closeReason CloseReason
     */
    @OnClose
    public void onClose(WebSocketSession session, CloseReason closeReason) {
        session.get(STATE_KEY, SessionState.class).ifPresent(SessionState::dispose);
        if (LOG.isTraceEnabled()) {
            LOG.trace("Closed websocket connection with id {} with reason {}", session.getId(), closeReason);
        }
    }

    /**
     * Called when there is an error with the websocket.
     *
     * @param session WebSocketSession
     * @param t Throwable, the cause of the error
     */
    @OnError
    public void onError(WebSocketSession session, Throwable t) {
        if (LOG.isDebugEnabled()) {
            LOG.debug("Error websocket connection with id {} with error {}", session.getId(), t.getMessage());
        }
        if (t instanceof CodecException || t instanceof InstantiationError) {
            session.close(new CloseReason(4400, "Invalid message."));
        }
    }

    /**
     * Runs an operation, which disposing the subscriber cancels, whether it has started or not.
     */
    private static final class OperationSubscriber extends BaseSubscriber<Message> {

        private final String operationId;

        private final String sessionId;

        OperationSubscriber(String operationId, String sessionId) {
            this.operationId = operationId;
            this.sessionId = sessionId;
        }

        @Override
        protected void hookOnError(Throwable e) {
            LOG.debug("graphql-ws operation {} for session id {} failed: {}", operationId, sessionId, e.getMessage());
        }
    }

    /**
     * The graphql-ws state of one connection.
     */
    static final class SessionState {

        private final AtomicBoolean initialised = new AtomicBoolean();

        private final ConcurrentMap<String, Disposable> operations = new ConcurrentHashMap<>();

        private void dispose() {
            operations.values().forEach(Disposable::dispose);
            operations.clear();
        }
    }
}
