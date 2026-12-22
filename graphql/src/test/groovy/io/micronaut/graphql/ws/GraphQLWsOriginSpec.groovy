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
package io.micronaut.graphql.ws

import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.runtime.server.EmbeddedServer
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.Unroll

import java.nio.charset.StandardCharsets
import java.util.stream.Stream

class GraphQLWsOriginSpec extends Specification {

    @AutoCleanup
    EmbeddedServer embeddedServer

    private void start(Map<String, Object> properties) {
        // the server of a test listens on a loopback address, whose requests Micronaut accepts
        // only from a local origin: that protection is turned off, so that the check of the
        // graphql-ws endpoint is what the tests see
        embeddedServer = ApplicationContext.run(EmbeddedServer, [
                "spec.name"                                  : GraphQLWsOriginSpec.simpleName,
                "micronaut.server.cors.localhost-pass-through": true,
                "micronaut.server.cors.origin-check"          : "NONE"] + properties, "websocket") as EmbeddedServer
    }

    /**
     * Sends a request and answers its status line.
     */
    private String request(String method, String path, Map<String, String> headers, String body = null) {
        Socket socket = new Socket("localhost", embeddedServer.port)
        try {
            socket.soTimeout = 5000
            StringBuilder request = new StringBuilder("${method} ${path} HTTP/1.1\r\n")
            headers.each { name, value -> request.append("${name}: ${value}\r\n") }
            byte[] bytes = body?.getBytes(StandardCharsets.UTF_8)
            if (bytes != null) {
                request.append("Content-Length: ${bytes.length}\r\n")
            }
            request.append("\r\n")
            socket.outputStream.write(request.toString().getBytes(StandardCharsets.US_ASCII))
            if (bytes != null) {
                socket.outputStream.write(bytes)
            }
            socket.outputStream.flush()
            return new BufferedReader(new InputStreamReader(socket.inputStream, StandardCharsets.US_ASCII)).readLine()
        } finally {
            socket.close()
        }
    }

    private String upgrade(String origin, String host = "localhost:${embeddedServer.port}", String path = "/graphql-ws", Map<String, String> extra = [:]) {
        Map<String, String> headers = extra + [
                "Host"                  : host,
                "Upgrade"               : "websocket",
                "Connection"            : "Upgrade",
                "Sec-WebSocket-Key"     : "dGhlIHNhbXBsZSBub25jZQ==",
                "Sec-WebSocket-Version" : "13",
                "Sec-WebSocket-Protocol": "graphql-transport-ws"]
        if (origin != null) {
            headers["Origin"] = origin
        }
        return request("GET", path, headers)
    }

    @Unroll
    void "by default, an upgrade request from #description is #outcome"() {
        given:
        start([:])

        expect:
        upgrade(origin == null ? null : origin.replace("PORT", String.valueOf(embeddedServer.port))).startsWith(status)

        where:
        description                     | origin                     || status
        "no origin, not a browser"      | null                       || "HTTP/1.1 101"
        "the origin of the server"      | "http://localhost:PORT"    || "HTTP/1.1 101"
        "the server's origin, any case" | "http://LOCALHOST:PORT"    || "HTTP/1.1 101"
        "another site"                  | "https://evil.example"     || "HTTP/1.1 403"
        "another port"                  | "http://localhost:1"       || "HTTP/1.1 403"
        "another scheme's default port" | "https://localhost"        || "HTTP/1.1 403"
        "an opaque origin"              | "null"                     || "HTTP/1.1 403"

        outcome = status.endsWith("101") ? "accepted" : "refused"
    }

    void "an origin behind a proxy that ends TLS is the server's when the Host header has no port"() {
        given:
        start([:])

        expect:
        upgrade("https://app.example", "app.example").startsWith("HTTP/1.1 101")
        upgrade("https://app.example", "app.example:8443").startsWith("HTTP/1.1 403")
    }

    void "behind a proxy that says it ended TLS, only a secure origin is the server's: #proxyHeader"() {
        given:
        start([:])

        expect:
        upgrade("https://app.example", "app.example", "/graphql-ws", proxyHeader).startsWith("HTTP/1.1 101")
        upgrade("http://app.example", "app.example", "/graphql-ws", proxyHeader).startsWith("HTTP/1.1 403")
        upgrade("ws://app.example", "app.example", "/graphql-ws", proxyHeader).startsWith("HTTP/1.1 403")

        where:
        proxyHeader << [["X-Forwarded-Proto": "https"], ["Forwarded": 'for=192.0.2.1;proto="https";host=app.example']]
    }

    @Unroll
    void "an http origin that matches the Host header is the server's only on a loopback host: #host"() {
        given:
        start([:])

        expect:
        upgrade("http://" + host, host).startsWith(status)

        where:
        host                 || status
        "localhost"          || "HTTP/1.1 101"
        "app.localhost:8080" || "HTTP/1.1 101"
        "127.0.0.1:8080"     || "HTTP/1.1 101"
        "[::1]:8080"         || "HTTP/1.1 101"
        "app.example"        || "HTTP/1.1 403"
        "app.example:8080"   || "HTTP/1.1 403"
        "192.168.1.10:8080"  || "HTTP/1.1 403"
        "127.0.0.1.example"  || "HTTP/1.1 403"
        "localhost.example"  || "HTTP/1.1 403"
    }

    void "an http origin that is listed is allowed"() {
        given:
        start(["graphql.graphql-ws.allowed-origins": ["http://app.example:8080"]])

        expect:
        upgrade("http://app.example:8080", "app.example:8080").startsWith("HTTP/1.1 101")
        upgrade("http://app.example", "app.example").startsWith("HTTP/1.1 403")
    }

    void "a listed origin is allowed besides the server's"() {
        given:
        start(["graphql.graphql-ws.allowed-origins": ["https://App.example/"]])

        expect:
        upgrade("https://app.example").startsWith("HTTP/1.1 101")
        upgrade("http://localhost:${embeddedServer.port}").startsWith("HTTP/1.1 101")
        upgrade("https://evil.example").startsWith("HTTP/1.1 403")
    }

    void "the wildcard allows every origin"() {
        given:
        start(["graphql.graphql-ws.allowed-origins": ["*"]])

        expect:
        upgrade("https://evil.example").startsWith("HTTP/1.1 101")
    }

    @Unroll
    void "the origin is checked at #requestPath for the path #path and the context path #contextPath"() {
        given:
        start(["graphql.graphql-ws.path": path] + (contextPath ? ["micronaut.server.context-path": contextPath] : [:]))
        String host = "localhost:${embeddedServer.port}"

        expect:
        upgrade("https://other.example", host, requestPath).startsWith("HTTP/1.1 403")
        upgrade("http://${host}", host, requestPath).startsWith("HTTP/1.1 101")

        where:
        path              | contextPath | requestPath
        "/ws/graphql"     | null        | "/ws/graphql"
        "graphql-ws"      | null        | "/graphql-ws"
        "ws/graphql"      | null        | "/ws/graphql"
        "graphql-ws/"     | null        | "/graphql-ws/"
        "/graphql-ws"     | "/app"      | "/app/graphql-ws"
        "graphql-ws"      | "/app"      | "/app/graphql-ws"
        "graphql-ws"      | "app"       | "/app/graphql-ws"
        "/app/graphql-ws" | "/app"      | "/app/app/graphql-ws"
    }

    void "the application does not start with a path that has a variable, unless every origin is allowed"() {
        when:
        start(["graphql.graphql-ws.path": "/ws/{tenant}"])

        then:
        def e = thrown(Exception)
        Stream.iterate(e as Throwable, { it != null }, { it.cause }).anyMatch {
            it instanceof ConfigurationException && it.message.contains("graphql.graphql-ws.path is a URI template, /ws/{tenant}")
        }

        when:
        start(["graphql.graphql-ws.path": "/ws/{tenant}", "graphql.graphql-ws.allowed-origins": ["*"]])

        then:
        upgrade("https://other.example", "localhost:${embeddedServer.port}", "/ws/one").startsWith("HTTP/1.1 101")
    }

    void "on a path the HTTP endpoint shares, only the upgrade request is checked"() {
        given:
        start(["graphql.graphql-ws.path": "/graphql"])

        expect: "the HTTP endpoint leaves cross-origin requests to CORS"
        request("POST", "/graphql", [
                "Host"        : "localhost:${embeddedServer.port}".toString(),
                "Origin"      : "https://evil.example",
                "Content-Type": "application/json",
                "Connection"  : "close"], '{"query":"{ foo }"}').startsWith("HTTP/1.1 200")

        and:
        upgrade("https://evil.example", "localhost:${embeddedServer.port}", "/graphql").startsWith("HTTP/1.1 403")
        upgrade("http://localhost:${embeddedServer.port}", "localhost:${embeddedServer.port}", "/graphql").startsWith("HTTP/1.1 101")
    }
}
