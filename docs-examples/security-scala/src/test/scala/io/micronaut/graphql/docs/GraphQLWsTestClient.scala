package io.micronaut.graphql.docs

import io.micronaut.json.JsonMapper
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.websocket.WebSocketClient
import io.micronaut.websocket.annotation.{ClientWebSocket, OnMessage}
import org.junit.jupiter.api.Assertions.{assertNotNull, assertTrue}
import reactor.core.publisher.Mono

import java.util.concurrent.{LinkedBlockingQueue, TimeUnit}
import scala.util.Using

/** A graphql-ws client for the tests, which queues the messages of the server. */
@ClientWebSocket(uri = "/graphql-ws", subprotocol = "graphql-transport-ws")
abstract class GraphQLWsTestClient extends AutoCloseable:

  private val messages = LinkedBlockingQueue[String]()

  @OnMessage
  def onMessage(message: String): Unit = messages.add(message)

  def send(message: String): Unit

  /** Returns the next message from the server, waiting for up to 10 seconds. */
  def next(): String =
    val message = messages.poll(10, TimeUnit.SECONDS)
    assertNotNull(message, "No message from the server")
    message

object GraphQLWsTestClient:

  /** Returns the first message the server answers an operation with, on a new graphql-ws connection. */
  def operation(server: EmbeddedServer, token: String, query: String): String =
    val json = server.getApplicationContext.getBean(classOf[JsonMapper])
    Using.Manager { use =>
      val client = use(server.getApplicationContext.createBean(classOf[WebSocketClient], server.getURI))
      val ws = use(Mono.from(client.connect(classOf[GraphQLWsTestClient], "/graphql-ws")).block())
      val init = java.util.Map.of("type", "connection_init", "payload", java.util.Map.of("token", token))
      ws.send(json.writeValueAsString(init))
      assertTrue(ws.next().contains("connection_ack"))
      val subscribe =
        java.util.Map.of("id", "1", "type", "subscribe", "payload", java.util.Map.of("query", query))
      ws.send(json.writeValueAsString(subscribe))
      ws.next()
    }.get
