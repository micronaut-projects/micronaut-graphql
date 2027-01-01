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
package io.micronaut.graphql.client.annotation;

import io.micronaut.aop.Introduction;
import io.micronaut.context.annotation.AliasFor;
import io.micronaut.http.client.HttpClientConfiguration;
import io.micronaut.http.client.annotation.Client;
import jakarta.inject.Singleton;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * Declares a GraphQL client: an interface whose abstract methods each run a GraphQL operation,
 * given by {@link GraphQLOperation}, against a GraphQL service.
 *
 * <p>Micronaut implements the interface when the application compiles. The GraphQL processor
 * ({@code micronaut-graphql-processor}) parses the document of each method, validates it against
 * the schema of the service, checks the method's parameters against the operation's variables
 * and its return type against the selected fields, and fails the build on a mismatch. At runtime
 * the client sends the document as it was compiled: nothing is parsed or validated again.</p>
 *
 * <p>Queries and mutations are sent with an HTTP {@code POST}, as the GraphQL over HTTP
 * specification describes, through the Micronaut HTTP client of the service: its configuration
 * under {@code micronaut.http.services.<id>}, service discovery and client filters apply.
 * Subscriptions are run over a WebSocket with the {@code graphql-transport-ws} protocol, or
 * over server-sent events, see {@link #subscriptionTransport()}. Client filters do not apply to
 * the handshake of a WebSocket.</p>
 *
 * <p>The annotation is a {@link Client}: a filter can be bound to one client, or to one of its
 * methods, with a binding annotation. For a member of {@code @Client} that this annotation lacks,
 * such as {@code plaintextMode}, add a {@code @Client} without an id beside it: it configures the
 * HTTP client of this service. One that names another id fails the build, as does one that names a
 * {@code configuration} class other than that of {@link #configuration()}.</p>
 *
 * <pre>{@code
 * @GraphQLClient("https://example.com")
 * interface LibraryClient {
 *     @GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }")
 *     Book book(String id);
 * }
 * }</pre>
 *
 * @since 6.0.0
 */
@Documented
@Retention(RUNTIME)
@Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
@Introduction
@Singleton
@Client
public @interface GraphQLClient {

    /**
     * @return the URL of the service, or its service id, as for the Micronaut HTTP client
     */
    @AliasFor(member = "id")
    @AliasFor(annotation = Client.class, member = "id")
    String value() default "";

    /**
     * @return the URL of the service, or its service id, as for the Micronaut HTTP client
     */
    @AliasFor(member = "value")
    @AliasFor(annotation = Client.class, member = "id")
    String id() default "";

    /**
     * @return the class of the bean that configures the HTTP client of this interface, instead of
     * the configuration of the service
     */
    @AliasFor(annotation = Client.class, member = "configuration")
    Class<? extends HttpClientConfiguration> configuration() default HttpClientConfiguration.class;

    /**
     * @return the path of the GraphQL endpoint, below the URL of the service
     */
    String path() default "/graphql";

    /**
     * @return the path of the {@code graphql-transport-ws} WebSocket endpoint, below the URL of the
     * service, for subscriptions run over a WebSocket
     */
    String webSocketPath() default "/graphql-ws";

    /**
     * @return how subscriptions are run
     */
    SubscriptionTransport subscriptionTransport() default SubscriptionTransport.WEBSOCKET;

    /**
     * The schema file of the service that the documents of the client are validated against when
     * the application compiles, relative to the directory of the GraphQL client files:
     * {@code src/main/resources/graphql-client}, or the directory that the
     * {@code micronaut.graphql.client.dir} processor option names. It may be outside that directory,
     * as {@code ../graphql/schema.graphqls} is, but not outside the project directory. An empty value validates the
     * documents without a schema: their syntax, and their variables against the method's
     * parameters.
     *
     * @return the schema file
     */
    String schema() default "schema.graphqls";

    /**
     * How the subscriptions of a client are run.
     */
    enum SubscriptionTransport {

        /**
         * Over a WebSocket, with the {@code graphql-transport-ws} protocol of graphql-ws. The
         * WebSocket client is that of the Netty HTTP client, {@code micronaut-http-client}.
         */
        WEBSOCKET,

        /**
         * Over server-sent events: an HTTP {@code POST} whose response is a stream of
         * {@code next} events, ended by a {@code complete} event, the distinct connections mode of
         * the GraphQL over server-sent events protocol.
         */
        SSE
    }
}
