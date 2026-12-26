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

import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import graphql.schema.idl.TypeRuntimeWiring
import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import jakarta.inject.Singleton
import reactor.core.publisher.Flux
import spock.lang.AutoCleanup
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class GraphQLWsPersistedDocumentsSpec extends Specification {

    @TempDir
    Path dir

    @AutoCleanup
    EmbeddedServer embeddedServer

    @AutoCleanup
    WebSocketClient wsClient

    void "over graphql-ws, only trusted documents are executed when only they may be"() {
        given:
        String hello = "{ hello }"
        Path manifest = dir.resolve("manifest.json")
        Files.writeString(manifest, "{\"${sha256(hello)}\": \"${hello}\"}")
        embeddedServer = ApplicationContext.run(EmbeddedServer, ["spec.name"                                : GraphQLWsPersistedDocumentsSpec.simpleName,
                                                                 "graphql.graphql-ws.enabled"               : true,
                                                                 "graphql.persisted-documents.enabled"      : true,
                                                                 "graphql.persisted-documents.trusted-only" : true,
                                                                 "graphql.persisted-documents.manifests"    : ["file:" + manifest]]) as EmbeddedServer
        wsClient = embeddedServer.applicationContext.createBean(WebSocketClient, embeddedServer.getURI())
        GraphQLWsClient client = Flux.from(wsClient.connect(GraphQLWsClient, "/graphql-ws")).blockFirst()
        client.send(new ConnectionInitMessage())

        expect:
        client.nextResponse() instanceof ConnectionAckMessage

        when:
        client.send(new SubscribeMessage("1", new SubscribeMessage.SubscribePayload(hello)))
        Message trusted = client.nextResponse()

        then:
        trusted instanceof NextMessage
        ((NextMessage) trusted).payload == [data: [hello: "world"]]

        when:
        client.nextResponse() // complete
        client.send(new SubscribeMessage("2", new SubscribeMessage.SubscribePayload("{ echo }")))
        Message rejected = client.nextResponse()

        then:
        rejected.payload.toString().contains("Only persisted documents may be executed")
        !rejected.payload.toString().contains("echoed")

        when: "executing a persisted document by documentId over graphql-ws"
        client.send(new SubscribeMessage("3", new SubscribeMessage.SubscribePayload(null, sha256(hello), null, null, null)))
        Message byId = client.nextResponse()

        then:
        byId instanceof NextMessage
        ((NextMessage) byId).payload == [data: [hello: "world"]]
    }

    private static String sha256(String document) {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(document.getBytes(StandardCharsets.UTF_8)))
    }

    @Factory
    @Requires(property = "spec.name", value = "GraphQLWsPersistedDocumentsSpec")
    static class SchemaFactory {

        @Bean
        @Singleton
        GraphQL graphQL() {
            def registry = new SchemaParser().parse("type Query { hello: String echo: String }")
            def wiring = RuntimeWiring.newRuntimeWiring()
                    .type(TypeRuntimeWiring.newTypeWiring("Query")
                            .dataFetcher("hello", { "world" } as DataFetcher)
                            .dataFetcher("echo", { "echoed" } as DataFetcher))
                    .build()
            return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build()
        }
    }
}
