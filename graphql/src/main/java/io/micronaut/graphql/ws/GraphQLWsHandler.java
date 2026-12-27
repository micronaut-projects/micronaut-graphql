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
import graphql.GraphQLContext;
import graphql.incremental.IncrementalExecutionResult;
import graphql.language.OperationDefinition;
import io.micronaut.graphql.ContextFlux;
import io.micronaut.graphql.ExecutionResults;
import io.micronaut.graphql.GraphQLConfiguration;
import io.micronaut.graphql.GraphQLExecutionConfiguration;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.graphql.GraphQLRequest;
import io.micronaut.graphql.HttpStatusMessages;
import io.micronaut.graphql.IncrementalResults;
import io.micronaut.graphql.StreamErrors;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.util.StringUtils;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.codec.CodecException;
import io.micronaut.http.exceptions.HttpStatusException;
import io.micronaut.scheduling.ScheduledExecutorTaskScheduler;
import io.micronaut.websocket.CloseReason;
import io.micronaut.websocket.WebSocketSession;
import io.micronaut.websocket.annotation.OnClose;
import io.micronaut.websocket.annotation.OnError;
import io.micronaut.websocket.annotation.OnMessage;
import io.micronaut.websocket.annotation.OnOpen;
import io.micronaut.websocket.annotation.ServerWebSocket;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.util.context.ContextView;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * WebSocket request handler for the graphql-ws protocol. Supports the 'graphql-transport-ws' WebSocket sub-protocol.
 *
 * <p>The handler is a singleton shared by every connection, so it keeps the protocol state of
 * each connection, keyed by its {@link WebSocketSession}: operation ids are scoped to their
 * connection, and closing a connection cancels its operations. The state is not kept in the
 * attributes of the session, which are those of the HTTP session when Micronaut Session is used,
 * and so are shared by every connection of a browser.</p>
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
    subprotocols = GraphQLWsHandler.SUBPROTOCOL
)
@Requires(property = GraphQLWsConfiguration.ENABLED_CONFIG, value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
public class GraphQLWsHandler {

    /**
     * The WebSocket subprotocol of the graphql-ws protocol.
     */
    static final String SUBPROTOCOL = "graphql-transport-ws";

    private static final Logger LOG = LoggerFactory.getLogger(GraphQLWsHandler.class);

    private static final int MAX_CLOSE_REASON_BYTES = 123;

    private final ScheduledExecutorTaskScheduler scheduler;

    private final GraphQLExecutor executor;

    private final GraphQLWsConfiguration configuration;

    private final List<GraphQLWsConnectionInterceptor> interceptors;

    private final String defaultErrorMessage;

    private final Set<OperationDefinition.Operation> allowedOperations;

    /**
     * The state of each open connection, keyed by the identity of its session.
     */
    private final ConcurrentMap<SessionKey, SessionState> sessions = new ConcurrentHashMap<>();

    /**
     * Constructor for the graphql-ws WebSocket handler.
     *
     * @param scheduler              The task scheduler for timeouts and keep-alive pings.
     * @param executor               The executor of GraphQL operations.
     * @param configuration          The configuration of the graphql-ws support.
     * @param interceptors           The handlers of {@code connection_init} messages.
     * @param executionConfiguration The execution configuration providing the default error message.
     * @since 6.0.0
     */
    @Inject
    public GraphQLWsHandler(ScheduledExecutorTaskScheduler scheduler,
                            GraphQLExecutor executor,
                            GraphQLWsConfiguration configuration,
                            List<GraphQLWsConnectionInterceptor> interceptors,
                            GraphQLExecutionConfiguration executionConfiguration) {
        this.scheduler = scheduler;
        this.executor = executor;
        this.configuration = configuration;
        List<GraphQLWsConnectionInterceptor> sorted = new ArrayList<>(interceptors);
        OrderUtil.sort(sorted);
        this.interceptors = List.copyOf(sorted);
        this.defaultErrorMessage = executionConfiguration.getErrors().getDefaultMessage();
        this.allowedOperations = configuration.isMutationsEnabled()
            ? EnumSet.allOf(OperationDefinition.Operation.class)
            : EnumSet.of(OperationDefinition.Operation.QUERY, OperationDefinition.Operation.SUBSCRIPTION);
    }

    /**
     * Called when the connection is opened. We store the original request, since interceptors and
     * data fetchers may need it. A connection that did not negotiate the
     * {@code graphql-transport-ws} subprotocol is closed with {@code 4406}, as the protocol
     * specifies.
     *
     * @param session WebSocketSession
     * @param request HttpRequest
     */
    @OnOpen
    @SuppressWarnings("rawtypes")
    public void onOpen(WebSocketSession session, HttpRequest request) {
        if (!SUBPROTOCOL.equals(session.getSubprotocol().orElse(null))) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Closing websocket connection with id {}, which did not negotiate the {} subprotocol", session.getId(), SUBPROTOCOL);
            }
            session.close(new CloseReason(4406, "Subprotocol not acceptable."));
            return;
        }
        SessionState state = new SessionState(request);
        sessions.put(new SessionKey(session), state);
        if (!session.isOpen()) {
            // when these methods run on an executor, the connection can close, and its close be
            // handled, before its open is
            remove(session);
            return;
        }
        // runs until the connection is acknowledged or rejected, so that it also ends a connection
        // whose interceptors do not finish
        state.setInitTimeout(scheduler.schedule(configuration.getConnectionInitWaitTimeout(), () -> {
            if (!state.claimInitClose()) {
                return;
            }
            if (session.isOpen()) {
                session.close(new CloseReason(4408, "Connection initialisation timeout."));
            } else {
                // its close was handled before its open, while it was still closing
                remove(session);
            }
        }));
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
        SessionState state = state(session);
        if (state == null) {
            return Mono.error(new IllegalStateException("The graphql-ws state of the WebSocket connection could not be retrieved."));
        }
        return switch (message) {
            case ConnectionInitMessage init -> {
                traceReceived("connection initialisation request", session);
                yield state.init.compareAndSet(SessionState.NOT_INITIALISED, SessionState.INITIALISING)
                    ? initialise(init, session, state)
                    : tooManyInitialisationRequests(session);
            }
            case PingMessage ping -> {
                traceReceived("a ping message", session);
                yield session.send(ping.getPayload() == null ? new PongMessage() : new PongMessage(ping.getPayload()));
            }
            case PongMessage _ -> Mono.empty();
            case SubscribeMessage subscribe -> {
                traceReceived("subscription message", session);
                // the operation outlives the returned publisher, so it is started with the context
                // of the framework's subscriber, such as the originating request
                yield state.init.get() == SessionState.ACKNOWLEDGED
                    ? Mono.deferContextual(context -> subscribe(subscribe, session, state, context))
                    : unauthorized(session);
            }
            case CompleteMessage complete -> {
                traceReceived("complete message", session);
                if (state.removeOperation(complete.getId())) {
                    // the operation's own end finds it already removed, so it is armed here
                    armIdleTimer(session, state);
                }
                yield Mono.empty();
            }
            case ConnectionAckMessage _, NextMessage _, ErrorMessage _ -> {
                // only the server sends these
                if (session.isOpen()) {
                    session.close(new CloseReason(4400, "Invalid message."));
                }
                yield Mono.empty();
            }
        };
    }

    private static void traceReceived(String what, WebSocketSession session) {
        if (LOG.isTraceEnabled()) {
            LOG.trace("Received {} for session id {}", what, session.getId());
        }
    }

    /**
     * Runs the connection interceptors, then acknowledges the connection, or closes it if one of
     * them fails, as {@link #rejection(Throwable)} tells. The connection reads no further message until this
     * completes, so a {@code subscribe} message sent meanwhile waits for the acknowledgement.
     * The connection initialisation timeout keeps running meanwhile, and closing the connection
     * cancels the interceptors.
     */
    private Mono<Message> initialise(ConnectionInitMessage init, WebSocketSession session, SessionState state) {
        Map<String, Object> payload = init.getPayload() == null ? Map.of() : Collections.unmodifiableMap(init.getPayload());
        state.initPayload = payload;
        // an interceptor that waits for a value completes on a thread that runs in no context, where
        // the next one is called
        PropagatedContext propagated = PropagatedContext.getOrEmpty();
        Mono<Map<String, Object>> ackPayload = Flux.fromIterable(interceptors)
            .concatMap(interceptor -> StreamErrors.signalled(propagated,
                () -> ContextFlux.inCurrent(interceptor.onConnectionInit(payload, session, state.context))))
            .takeUntilOther(state.whenClosed())
            .collect(LinkedHashMap<String, Object>::new, Map::putAll)
            .map(map -> (Map<String, Object>) map)
            .onErrorResume(e -> StreamErrors.signalled(propagated, () -> rejected(StreamErrors.unwrap(e), session, state)));
        return ackPayload.flatMap(entries -> {
            // the initialisation timeout may have closed the connection meanwhile
            if (!state.acknowledge() || !session.isOpen()) {
                return Mono.empty();
            }
            startKeepAlive(session, state);
            armIdleTimer(session, state);
            return send(session, entries.isEmpty() ? new ConnectionAckMessage() : new ConnectionAckMessage(entries), propagated);
        });
    }

    /**
     * Closes a connection whose interceptors failed, unless the initialisation timeout did.
     */
    private static Mono<Map<String, Object>> rejected(Throwable cause, WebSocketSession session, SessionState state) {
        if (cause instanceof Error) {
            LOG.error("Error initialising the graphql-ws connection with session id {}: {}", session.getId(), cause.getMessage(), cause);
        } else if (LOG.isDebugEnabled()) {
            LOG.debug("Rejected the graphql-ws connection with session id {}: {}", session.getId(), cause.getMessage());
        }
        if (state.claimInitClose() && session.isOpen()) {
            session.close(rejection(cause));
        }
        return Mono.empty();
    }

    /**
     * The close of a connection that an interceptor rejected. An {@link HttpStatusException}
     * chooses the code: {@code 4000} plus a {@code 4xx} status, such as {@code 4401} for
     * {@code 401 Unauthorized}, or {@code 4500} for any other status, with its message as the
     * reason. Any other failure closes the connection with {@code 4403}.
     */
    private static CloseReason rejection(Throwable e) {
        if (e instanceof HttpStatusException statusException) {
            int status = statusException.getStatus().getCode();
            int code = status >= 400 && status < 500 ? 4000 + status : 4500;
            String message = HttpStatusMessages.message(statusException);
            String reason = message.isBlank() ? statusException.getStatus().getReason() + "." : message;
            return new CloseReason(code, truncateCloseReason(reason));
        }
        return new CloseReason(4403, "Forbidden.");
    }

    private void startKeepAlive(WebSocketSession session, SessionState state) {
        Duration keepAlive = configuration.getKeepAlive();
        if (keepAlive == null || keepAlive.isZero() || keepAlive.isNegative() || state.keepAlive.get() != null) {
            return;
        }
        state.setKeepAlive(scheduler.scheduleAtFixedRate(keepAlive, keepAlive, () -> {
            if (session.isOpen()) {
                try {
                    session.sendAsync(new PingMessage());
                } catch (RuntimeException e) {
                    LOG.debug("Failed to send graphql-ws keep-alive ping for session id {}: {}", session.getId(), e.getMessage());
                }
            }
        }));
    }

    /**
     * Closes the connection if it runs no operation for the idle timeout. The session has one
     * idle timer, which this replaces, and which starting an operation cancels. Each starts an
     * idle period of its own: the callback of an earlier timer that already runs, which
     * cancelling it cannot stop, does nothing.
     */
    private void armIdleTimer(WebSocketSession session, SessionState state) {
        Duration idleTimeout = configuration.getIdleTimeout();
        if (idleTimeout == null || idleTimeout.isZero() || idleTimeout.isNegative()) {
            return;
        }
        long period = state.newIdlePeriod();
        // installed only while its period is current: an earlier call that installs last does not replace it
        state.installIdleTimer(period, scheduler.schedule(idleTimeout, () -> {
            // no operation can start once the close is claimed
            if (state.claimIdleClose(period) && session.isOpen()) {
                session.close(new CloseReason(CloseReason.NORMAL.getCode(), "Idle timeout."));
            }
        }));
    }

    private Mono<Message> subscribe(SubscribeMessage subscribeMessage, WebSocketSession session, SessionState state, ContextView context) {
        String id = subscribeMessage.getId();
        HttpRequest<?> request = state.httpRequest;
        if (request == null) {
            return Mono.error(new IllegalStateException("The HTTP request from the original WebSocket connection could not be retrieved."));
        }
        int maxOperations = configuration.getMaxOperations();
        Disposable.Swap operation = Disposables.swap();
        SessionState.Admission admission = state.admit(id, operation, maxOperations);
        if (admission == SessionState.Admission.CLOSING) {
            // the idle timeout or session closure ended the connection
            return Mono.empty();
        }
        if (admission == SessionState.Admission.LIMIT_EXCEEDED) {
            return Mono.from(session.send(error(id,
                "The connection already runs the maximum number of operations, " + maxOperations)));
        }
        if (admission == SessionState.Admission.DUPLICATE) {
            return subscriberAlreadyExists(id, session);
        }
        SubscribeMessage.SubscribePayload payload = subscribeMessage.getSubscribePayload();
        String query = payload.getQuery();
        String documentId = payload.getDocumentId();
        if (query != null && documentId != null) {
            // the id stays reserved until the client has been told, as for an operation that fails.
            // The send is the operation, so that a complete message from the client cancels it
            // before the id can be used again
            Mono<Message> refusal = Mono.<Message>from(session.send(error(id,
                "A request cannot have both a query and a documentId")))
                .doFinally(signal -> release(id, operation, session, state))
                .contextWrite(context);
            start(id, session, operation, refusal);
            return Mono.empty();
        }
        GraphQLRequest graphQLRequest = GraphQLRequest.builder(query == null ? "" : query)
            .documentId(documentId)
            .operationName(payload.getOperationName())
            .variables(payload.getVariables())
            .extensions(payload.getExtensions())
            .locale(request.getLocale().orElse(null))
            .httpRequest(request)
            .transport(GraphQLRequest.Transport.WEBSOCKET)
            .allowedOperations(allowedOperations)
            // each incremental payload of an operation that defers fragments is a next message
            .incrementalDelivery(true)
            .build();
        Map<String, Object> initPayload = state.initPayload;
        graphQLRequest.configureExecutionInput(input -> input.graphQLContext(entries -> entries
            .of(state.context)
            .put(GraphQLWsConnectionInterceptor.SESSION_CONTEXT_KEY, session)
            .put(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY, initPayload)));

        // the results are written on whatever thread gives them, in the context of the request
        // that opened the connection, which its messages are handled in
        PropagatedContext propagated = PropagatedContext.getOrEmpty();
        AtomicBoolean failed = new AtomicBoolean();
        // whether the execution has given its result: a failure after that, such as one of the
        // events of a subscription, is no refusal
        AtomicBoolean executed = new AtomicBoolean();
        // deferred, so that an exception thrown by execute itself ends the operation with an error;
        // disposing the operation cancels the execution
        Flux<Message> messages = Mono.fromCompletionStage(() -> StreamErrors.signalled(() -> executor.execute(graphQLRequest)))
            // completed as the operation was disposed
            .doOnDiscard(ExecutionResult.class, ExecutionResults::discard)
            .flatMapMany(executionResult -> {
                executed.set(true);
                return messages(id, executionResult, propagated);
            })
            .onErrorResume(e -> Mono.just(StreamErrors.signalled(propagated, () -> failed(id, session, e, !executed.get()))))
            // an error message ends the operation, without a complete message
            .takeUntil(ErrorMessage.class::isInstance)
            .doOnNext(m -> {
                if (m instanceof ErrorMessage) {
                    failed.set(true);
                }
            })
            .concatWith(Mono.fromSupplier(() -> failed.get() ? null : new CompleteMessage(id)));

        Flux<Message> sends = messages
            .concatMap(message -> send(session, message, propagated))
            // the error message is part of the operation, so that its id is released only once
            // the client has been told, and a new operation with the id cannot receive it
            .onErrorResume(e -> StreamErrors.signalled(propagated, () -> sendFailed(id, session, e, propagated)))
            .doFinally(signal -> release(id, operation, session, state))
            .contextWrite(context);
        start(id, session, operation, sends);
        return Mono.empty();
    }

    /**
     * Releases the id of an operation that ended, unless a complete message or the close of the
     * connection already did, and starts the idle period if it was the last one.
     */
    private void release(String id, Disposable operation, WebSocketSession session, SessionState state) {
        if (state.removeOperation(id, operation)) {
            armIdleTimer(session, state);
        }
    }

    /**
     * Starts an operation, unless it has been disposed. Its subscriber can be cancelled before it
     * is subscribed: subscribing can execute the operation and send its results before it returns,
     * while the client completes the operation or the connection closes.
     */
    private static void start(String id, WebSocketSession session, Disposable.Swap operation, Publisher<Message> sends) {
        OperationSubscriber subscriber = new OperationSubscriber(id, session.getId());
        if (operation.update(subscriber)) {
            sends.subscribe(subscriber);
        }
    }

    /**
     * The {@code error} message of an operation that failed. A refusal, an
     * {@link HttpStatusException} that an interceptor throws before the execution gives its
     * result, for example for an unauthenticated request, tells the client the message that HTTP
     * would, and is not an error of the server. Any other failure is logged, and the client is told
     * the default message. A failure of the source of a subscription, other than a
     * {@link VirtualMachineError}, does not come here: the {@link GraphQLExecutor} gives it as a
     * last result with its error.
     *
     * @param refusable whether the failure happened before the execution gave its result
     */
    private ErrorMessage failed(String id, WebSocketSession session, Throwable e, boolean refusable) {
        Throwable cause = StreamErrors.unwrap(e);
        if (refusable && cause instanceof HttpStatusException refusal) {
            String message = HttpStatusMessages.message(refusal);
            if (LOG.isDebugEnabled()) {
                LOG.debug("Refused graphql-ws operation {} for session id {}: {}", id, session.getId(), message);
            }
            return error(id, message);
        }
        LOG.error("Error executing graphql-ws operation {} for session id {}: {}", id, session.getId(), cause.getMessage(), cause);
        return error(id, defaultErrorMessage);
    }

    private static ErrorMessage error(String id, String message) {
        return new ErrorMessage(id, List.of(Map.of("message", message)));
    }

    /**
     * A message of the operation could not be sent, for example because a result could not be
     * encoded. The operation has ended, so the client is told with an {@code error} message, or,
     * if that cannot be sent either, by closing the connection.
     */
    private Mono<Message> sendFailed(String id, WebSocketSession session, Throwable e, PropagatedContext propagated) {
        if (!session.isOpen()) {
            if (LOG.isDebugEnabled()) {
                LOG.debug("Could not send graphql-ws operation {} to closed session id {}: {}", id, session.getId(), e.getMessage());
            }
            return Mono.empty();
        }
        LOG.error("Error sending graphql-ws operation {} for session id {}: {}", id, session.getId(), e.getMessage(), e);
        return send(session, error(id, defaultErrorMessage), propagated)
            .onErrorResume(sendError -> {
                if (session.isOpen()) {
                    session.close(new CloseReason(4500, truncateCloseReason(defaultErrorMessage + ".")));
                }
                return Mono.empty();
            });
    }

    /**
     * @param context the context that the messages are made in, on whatever thread gives the results
     * @return the messages of the results of an operation: one for a query or a mutation, one for
     * each event of a subscription, or one for the initial result of an operation that defers
     * fragments and one for each of its incremental payloads, as the {@code next} message of the
     * graphql-ws protocol carries an {@code ExecutionResult} or an {@code ExecutionPatchResult}
     */
    private static Flux<Message> messages(String id, ExecutionResult executionResult, PropagatedContext context) {
        if (executionResult instanceof IncrementalExecutionResult incremental) {
            return IncrementalResults.stream(incremental, context, initial -> toMessage(id, initial),
                payload -> new NextMessage(id, payload.toSpecification()));
        }
        return results(executionResult).map(result -> StreamErrors.signalled(context, () -> toMessage(id, result)));
    }

    /**
     * Sends a message, which is encoded in the context, and fails with whatever encoding it throws.
     */
    private static Mono<Message> send(WebSocketSession session, Message message, PropagatedContext context) {
        if (!session.isOpen()) {
            return Mono.empty();
        }
        return Mono.fromFuture(() -> StreamErrors.signalled(context, () -> session.sendAsync(message)));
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
        session.close(new CloseReason(4409, truncateCloseReason("Subscriber for " + id + " already exists.")));
        return Mono.empty();
    }

    private static String truncateCloseReason(String reason) {
        byte[] utf8 = reason.getBytes(StandardCharsets.UTF_8);
        if (utf8.length <= MAX_CLOSE_REASON_BYTES) {
            return reason;
        }
        ByteBuffer out = ByteBuffer.allocate(MAX_CLOSE_REASON_BYTES);
        StandardCharsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.IGNORE)
            .onUnmappableCharacter(CodingErrorAction.IGNORE)
            .encode(CharBuffer.wrap(reason), out, true);
        return new String(out.array(), 0, out.position(), StandardCharsets.UTF_8);
    }

    /**
     * Called when the connection is closed. Cancels the operations of the connection.
     *
     * @param session WebSocketSession
     * @param closeReason CloseReason
     */
    @OnClose
    public void onClose(WebSocketSession session, CloseReason closeReason) {
        remove(session);
        if (LOG.isTraceEnabled()) {
            LOG.trace("Closed websocket connection with id {} with reason {}", session.getId(), closeReason);
        }
    }

    /**
     * Drops the state of a connection, which cancels its operations and its timers.
     */
    private void remove(WebSocketSession session) {
        SessionState state = sessions.remove(new SessionKey(session));
        if (state != null) {
            state.dispose();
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
        if (t instanceof CodecException || t instanceof InstantiationError || t instanceof InstantiationException) {
            session.close(new CloseReason(4400, "Invalid message."));
        }
    }

    /**
     * @param session the session of a connection
     * @return the graphql-ws state of the connection, or {@code null} if it is not open
     */
    @Nullable SessionState state(WebSocketSession session) {
        return sessions.get(new SessionKey(session));
    }

    /**
     * The key of a connection: its session, compared by identity, since the id of a session is
     * the {@code Sec-WebSocket-Key} the client chose, which two connections can share.
     *
     * @param session the session
     */
    private record SessionKey(WebSocketSession session) {

        @Override
        public boolean equals(Object o) {
            return o instanceof SessionKey other && other.session == session;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(session);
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

        static final int NOT_INITIALISED = 0;
        static final int INITIALISING = 1;
        static final int ACKNOWLEDGED = 2;
        static final int INIT_CLOSING = 3;

        private final AtomicInteger init = new AtomicInteger(NOT_INITIALISED);

        private final ConcurrentMap<String, Disposable> operations = new ConcurrentHashMap<>();

        private final AtomicReference<@Nullable ScheduledFuture<?>> initTimeout = new AtomicReference<>();

        private final AtomicReference<@Nullable ScheduledFuture<?>> keepAlive = new AtomicReference<>();

        private final AtomicReference<@Nullable ScheduledFuture<?>> idleTimer = new AtomicReference<>();

        private final AtomicLong idlePeriod = new AtomicLong();

        private boolean idleClosing;

        private volatile boolean closed;

        private volatile Map<String, Object> initPayload = Map.of();

        /**
         * What the interceptors keep of the connection, for its operations.
         */
        private final GraphQLContext context = GraphQLContext.newContext().build();

        private final Sinks.Empty<Void> closedSignal = Sinks.empty();

        private final @Nullable HttpRequest<?> httpRequest;

        SessionState() {
            this(null);
        }

        /**
         * @param httpRequest the request that opened the connection
         */
        SessionState(@Nullable HttpRequest<?> httpRequest) {
            this.httpRequest = httpRequest;
        }

        private void setInitTimeout(ScheduledFuture<?> timer) {
            replace(initTimeout, timer);
        }

        /**
         * Acknowledges the connection, which ends its initialisation timeout, unless the timeout
         * or a rejection has claimed its close.
         *
         * @return whether the connection is acknowledged
         */
        private boolean acknowledge() {
            if (closed || !init.compareAndSet(INITIALISING, ACKNOWLEDGED)) {
                return false;
            }
            replace(initTimeout, null);
            return true;
        }

        /**
         * Claims the close of a connection that is not acknowledged, for the initialisation
         * timeout or a rejection, which ends the initialisation timeout.
         *
         * @return whether the connection was not acknowledged, and its close not yet claimed
         */
        private boolean claimInitClose() {
            int current = init.get();
            while (current == NOT_INITIALISED || current == INITIALISING) {
                if (init.compareAndSet(current, INIT_CLOSING)) {
                    replace(initTimeout, null);
                    return true;
                }
                current = init.get();
            }
            return false;
        }

        /**
         * @return a publisher that completes when the connection closes
         */
        private Mono<Void> whenClosed() {
            return closedSignal.asMono();
        }

        private void setKeepAlive(ScheduledFuture<?> timer) {
            replace(keepAlive, timer);
        }

        /**
         * Ends the current idle period, and starts another.
         *
         * @return the new idle period
         */
        synchronized long newIdlePeriod() {
            return idlePeriod.incrementAndGet();
        }

        /**
         * Installs the timer of an idle period, if the period is still the current one, and
         * cancels the timer it replaces. Otherwise, a later period has begun, and the timer is
         * cancelled instead.
         *
         * @param period the idle period
         * @param timer  its timer
         */
        synchronized void installIdleTimer(long period, ScheduledFuture<?> timer) {
            if (closed || idleClosing || idlePeriod.get() != period) {
                timer.cancel(false);
                return;
            }
            setIdleTimer(timer);
        }

        /**
         * Claims the close of an idle connection: once claimed, no operation is admitted.
         *
         * @param period the idle period of the timer that expired
         * @return whether the connection has run no operation since the period started, which it
         * is now closed for
         */
        synchronized boolean claimIdleClose(long period) {
            if (idleClosing || idlePeriod.get() != period || !operations.isEmpty()) {
                return false;
            }
            idleClosing = true;
            return true;
        }

        /**
         * Admits an operation, which ends the idle period and cancels its timer, unless the idle
         * timeout has claimed the close of the connection.
         *
         * @param id        the id of the operation
         * @param operation the operation
         * @return whether it is admitted
         */
        synchronized Admission admit(String id, Disposable operation) {
            return admit(id, operation, 0);
        }

        synchronized Admission admit(String id, Disposable operation, int maxOperations) {
            if (closed || idleClosing) {
                return Admission.CLOSING;
            }
            if (operations.containsKey(id)) {
                return Admission.DUPLICATE;
            }
            if (maxOperations > 0 && operations.size() >= maxOperations) {
                return Admission.LIMIT_EXCEEDED;
            }
            operations.put(id, operation);
            idlePeriod.incrementAndGet();
            setIdleTimer(null);
            return Admission.ADMITTED;
        }

        /**
         * Removes an operation and cancels it, without the lock, since cancelling it runs the code
         * of the application, such as that of the source of a subscription's events.
         *
         * @param id the id of the operation
         * @return whether the connection now runs no operation, and is to stay open
         */
        boolean removeOperation(String id) {
            Disposable operation;
            boolean idle;
            synchronized (this) {
                operation = operations.remove(id);
                idle = operation != null && !closed && !idleClosing && operations.isEmpty();
            }
            if (operation != null) {
                operation.dispose();
            }
            return idle;
        }

        synchronized boolean removeOperation(String id, Disposable expected) {
            if (operations.remove(id, expected)) {
                return !closed && !idleClosing && operations.isEmpty();
            }
            return false;
        }

        /**
         * Whether an operation is admitted.
         */
        enum Admission {
            ADMITTED,
            DUPLICATE,
            LIMIT_EXCEEDED,
            CLOSING
        }

        /**
         * @param timer the new idle timer, or {@code null} to cancel the current one
         */
        private void setIdleTimer(@Nullable ScheduledFuture<?> timer) {
            replace(idleTimer, timer);
        }

        private void replace(AtomicReference<@Nullable ScheduledFuture<?>> slot, @Nullable ScheduledFuture<?> timer) {
            ScheduledFuture<?> previous = slot.getAndSet(timer);
            if (previous != null) {
                previous.cancel(false);
            }
            if (closed && timer != null && slot.compareAndSet(timer, null)) {
                // armed while the session closed
                timer.cancel(false);
            }
        }

        private void dispose() {
            List<Disposable> running;
            synchronized (this) {
                // no operation is admitted, and no timer installed, from here on
                closed = true;
                replace(initTimeout, null);
                replace(keepAlive, null);
                replace(idleTimer, null);
                running = List.copyOf(operations.values());
                operations.clear();
            }
            // without the lock, as cancelling the interceptors and the operations runs the code of
            // the application
            closedSignal.tryEmitEmpty();
            running.forEach(Disposable::dispose);
        }
    }
}
