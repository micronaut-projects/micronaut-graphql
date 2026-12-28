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
package io.micronaut.graphql.test;

import io.micronaut.core.type.Argument;
import io.micronaut.graphql.GraphQLExecutor;
import io.micronaut.json.JsonMapper;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.security.Principal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Runs GraphQL requests and asserts on their responses, for tests. A failed assertion throws an
 * {@link AssertionError}, so the tester works with any test framework.
 *
 * <pre>{@code
 * tester.document("{ books { title } }")
 *     .execute()
 *     .path("books[0].title").entity(String.class).isEqualTo("Excession");
 * }</pre>
 *
 * <p>The errors of a response are checked when its data is accessed through {@link Response#path(String)}:
 * an error that is not {@linkplain Errors#filter(Predicate) filtered} or
 * {@linkplain Errors#expect(Predicate) expected} fails the assertion.</p>
 *
 * <p>In a {@code @MicronautTest}, a tester that runs requests in process is a bean. To test over
 * HTTP, use {@link HttpGraphQLTransport}.</p>
 *
 * @since 6.0.0
 */
public interface GraphQLTester {

    /**
     * The classpath folder that {@link #documentName(String)} reads documents from.
     */
    String DOCUMENTS_FOLDER = "graphql-test/";

    /**
     * Starts a request.
     *
     * @param document the GraphQL document
     * @return the request
     */
    Request document(String document);

    /**
     * Starts a request with a document from the classpath: {@code graphql-test/<name>.graphql},
     * or {@code .gql}.
     *
     * @param name the name of the document
     * @return the request
     */
    Request documentName(String name);

    /**
     * Starts a request that references a persisted document by its identifier.
     *
     * @param documentId the persisted document identifier
     * @return the request
     * @since 6.0.0
     */
    Request documentId(String documentId);

    /**
     * @param timeout how long to wait for a response; must be positive
     * @return a tester that waits that long
     */
    GraphQLTester withTimeout(Duration timeout);

    /**
     * Adds a default header sent with every request created from this tester. Request-level
     * headers set via {@link Request#header(String, String)} override defaults with the same name, in
     * any case.
     *
     * @param name  the header name
     * @param value the header value
     * @return a tester with the added default header
     * @since 6.0.0
     */
    GraphQLTester withHeader(String name, String value);

    /**
     * Adds default headers sent with every request created from this tester, as
     * {@link #withHeader(String, String)} does.
     *
     * @param headers the default headers
     * @return a tester with the added default headers
     * @since 6.0.0
     */
    GraphQLTester withHeaders(Map<String, String> headers);

    /**
     * Runs requests as a user. In process, a request is given an HTTP request whose principal is
     * the user, so that {@code HttpRequest.getUserPrincipal()}, a resolver parameter of type
     * {@code Authentication} or {@code Principal}, and the roles resolver of access annotations
     * such as {@code @RolesAllowed} and {@code @Secured}, which reads the roles of an
     * {@code Authentication}, all find it. Over HTTP, a request cannot be given a user: send the
     * credentials the application authenticates, such as an {@code Authorization} header, with
     * {@link Request#header(String, String)}. A transport that cannot run a request as a user
     * fails the request.
     *
     * @param user the user, such as an {@code Authentication} of Micronaut Security
     * @return a tester that runs requests as the user; this tester runs them as it did
     * @since 6.0.0
     */
    GraphQLTester withUser(Principal user);

    /**
     * Runs requests as a user with roles: an {@code Authentication} of Micronaut Security, which
     * must be on the classpath, as {@link #withUser(Principal)} does.
     *
     * @param name  the name of the user
     * @param roles the roles of the user
     * @return a tester that runs requests as the user; this tester runs them as it did
     * @since 6.0.0
     */
    GraphQLTester withUser(String name, String... roles);

    /**
     * Creates a tester that runs requests in process.
     *
     * @param executor   the executor
     * @param jsonMapper converts response values into entities
     * @return the tester
     */
    static GraphQLTester create(GraphQLExecutor executor, JsonMapper jsonMapper) {
        return create(new ExecutorGraphQLTransport(executor), jsonMapper);
    }

    /**
     * Creates a tester that runs requests with a transport.
     *
     * @param transport  the transport
     * @param jsonMapper converts response values into entities
     * @return the tester
     */
    static GraphQLTester create(GraphQLTransport transport, JsonMapper jsonMapper) {
        return new DefaultGraphQLTester(transport, jsonMapper, DefaultGraphQLTester.DEFAULT_TIMEOUT, null);
    }

    /**
     * A request.
     */
    interface Request {

        /**
         * @param operationName the operation of the document to run
         * @return this request
         */
        Request operationName(@Nullable String operationName);

        /**
         * @param name  the name of a variable
         * @param value its value
         * @return this request
         */
        Request variable(String name, @Nullable Object value);

        /**
         * @param variables variables
         * @return this request
         */
        Request variables(Map<String, ?> variables);

        /**
         * @param name  the name of an extension
         * @param value its value
         * @return this request
         */
        Request extension(String name, @Nullable Object value);

        /**
         * Adds a header to send with the request. Over HTTP it is a header of the HTTP request. In
         * process, the request is given an HTTP request that carries the headers, which the
         * interceptors, the execution input customizers and the resolvers read as they would those
         * of a request that came over HTTP. A transport that cannot send headers fails the request.
         *
         * @param name  the header name
         * @param value the header value
         * @return this request
         * @since 6.0.0
         */
        Request header(String name, String value);

        /**
         * Adds headers to send with the request, as {@link #header(String, String)} does.
         *
         * @param headers the headers to add
         * @return this request
         * @since 6.0.0
         */
        Request headers(Map<String, String> headers);

        /**
         * Runs the request and waits for its response. A subscription, whose responses are a
         * stream, is run with {@link #executeSubscription()}: this method throws an
         * {@link IllegalStateException} for one whose document the request has. A request that
         * names its document only by its hash, as a persisted document, has no document to tell
         * a subscription by: the server refuses to execute one, and its response has a GraphQL
         * error, which {@link Response#errors()} gives.
         *
         * @return the response
         */
        Response execute();

        /**
         * Runs the request, and verifies that its response has no errors.
         */
        void executeAndVerify();

        /**
         * Runs a subscription.
         *
         * @return the subscription
         */
        Subscription executeSubscription();

        /**
         * Runs an operation that defers fragments with {@code @defer}, which needs
         * {@code graphql.execution.incremental.enabled}. The responses are its initial result,
         * then each incremental payload, whose deferred data is under {@code incremental} in its
         * {@linkplain Response#toMap() map}.
         *
         * @return the responses
         * @since 6.0.0
         */
        Subscription executeIncremental();
    }

    /**
     * The responses of a subscription.
     */
    interface Subscription {

        /**
         * @return the responses, as they come; the subscription starts when this is subscribed to
         */
        Publisher<Response> toPublisher();

        /**
         * Waits for responses, and cancels the subscription.
         *
         * @param count how many responses to wait for
         * @return the responses, fewer if the subscription completes first
         */
        List<Response> take(int count);
    }

    /**
     * A response.
     */
    interface Response {

        /**
         * Navigates to a value of the response's data, after checking that its errors are all
         * filtered or expected.
         *
         * @param path a path such as {@code books[0].author.name}
         * @return the value at the path
         */
        Path path(String path);

        /**
         * @return the errors of the response
         */
        Errors errors();

        /**
         * @return the response, as the specification defines it, with data, errors and extensions
         */
        Map<String, @Nullable Object> toMap();
    }

    /**
     * A value of the data of a response.
     */
    interface Path {

        /**
         * @param path a path relative to this one
         * @return the value at it
         */
        Path path(String path);

        /**
         * Asserts the path has a value that is not null.
         *
         * @return this path
         */
        Path hasValue();

        /**
         * Asserts the path has a null value.
         *
         * @return this path
         */
        Path valueIsNull();

        /**
         * Asserts the path does not exist.
         *
         * @return this path
         */
        Path pathDoesNotExist();

        /**
         * Converts the value, which must not be null.
         *
         * @param type the type to convert it to
         * @param <T>  the type
         * @return the entity
         */
        <T> Entity<T> entity(Class<T> type);

        /**
         * Converts the value, which must not be null.
         *
         * @param type the type to convert it to
         * @param <T>  the type
         * @return the entity
         */
        <T> Entity<T> entity(Argument<T> type);

        /**
         * Converts the value, which must be a list.
         *
         * @param elementType the type of its elements
         * @param <T>         the type
         * @return the list
         */
        <T> EntityList<T> entityList(Class<T> elementType);

        /**
         * Converts the value, which must be a list.
         *
         * @param elementType the type of its elements
         * @param <T>         the type
         * @return the list
         * @since 6.0.0
         */
        <T> EntityList<T> entityList(Argument<T> elementType);
    }

    /**
     * A value converted to a type.
     *
     * @param <T> the type
     */
    interface Entity<T> {

        /**
         * @param expected the expected value
         * @return this entity
         */
        Entity<T> isEqualTo(@Nullable Object expected);

        /**
         * @param unexpected a value it must not equal
         * @return this entity
         */
        Entity<T> isNotEqualTo(@Nullable Object unexpected);

        /**
         * @param assertion assertions on the value
         * @return this entity
         */
        Entity<T> satisfies(Consumer<T> assertion);

        /**
         * @return the value
         */
        T get();
    }

    /**
     * A list converted to a type.
     *
     * @param <T> the type of its elements
     */
    interface EntityList<T> {

        /**
         * @param size the expected size
         * @return this list
         */
        EntityList<T> hasSize(int size);

        /**
         * @return this list, after asserting it is not empty
         */
        EntityList<T> isNotEmpty();

        /**
         * @param elements elements the list must contain, in any order
         * @return this list
         */
        @SuppressWarnings("unchecked")
        EntityList<T> contains(T... elements);

        /**
         * @param elements the elements the list must have, in order
         * @return this list
         */
        @SuppressWarnings("unchecked")
        EntityList<T> containsExactly(T... elements);

        /**
         * @param assertion assertions on the list
         * @return this list
         */
        EntityList<T> satisfies(Consumer<List<T>> assertion);

        /**
         * @return the list
         */
        List<T> get();
    }

    /**
     * The errors of a response.
     */
    interface Errors {

        /**
         * Ignores the errors that match.
         *
         * @param predicate matches errors
         * @return these errors
         */
        Errors filter(Predicate<ResponseError> predicate);

        /**
         * Asserts that an error matches, and ignores those that do.
         *
         * @param predicate matches errors
         * @return these errors
         */
        Errors expect(Predicate<ResponseError> predicate);

        /**
         * Asserts that every error is filtered or expected.
         *
         * @return these errors
         */
        Errors verify();

        /**
         * Runs assertions on all errors, which are then expected.
         *
         * @param assertion assertions on the errors
         * @return these errors
         */
        Errors satisfy(Consumer<List<ResponseError>> assertion);

        /**
         * Navigates to a value of the data, after checking that its errors are all filtered or
         * expected.
         *
         * @param path a path
         * @return the value at the path
         */
        Path path(String path);
    }
}
