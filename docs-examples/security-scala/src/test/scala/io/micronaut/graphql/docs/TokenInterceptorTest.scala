package io.micronaut.graphql.docs

import graphql.GraphQLContext
import io.micronaut.context.annotation.{Property, Requires}
import io.micronaut.graphql.docs.GraphQLWsTestClient.operation
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.{Inject, Singleton}
import org.junit.jupiter.api.Assertions.{assertEquals, assertFalse, assertThrows, assertTrue}
import org.junit.jupiter.api.Test
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono

import scala.jdk.CollectionConverters.*

@MicronautTest
@Property(name = "spec.name", value = "TokenInterceptorTest")
class TokenInterceptorTest @Inject() (server: EmbeddedServer, interceptor: TokenInterceptor):

  @Test
  def theUserOfTheOperationsOfAConnectionIsThatOfItsToken(): Unit =
    assertTrue(operation(server, "token-alice", "{ me }").contains("\"me\":\"alice\""))
    assertTrue(operation(server, "token-root", "{ me accounts }").contains("\"accounts\":42"))

  @Test
  def aConnectionWithAnUnknownTokenIsRejected(): Unit = assertRejected(java.util.Map.of("token", "nope"))

  @Test
  def aConnectionWithATokenThatIsNoStringIsRejected(): Unit = assertRejected(java.util.Map.of("token", 42))

  @Test
  def aConnectionWithoutATokenIsRejected(): Unit = assertRejected(java.util.Map.of())

  private def assertRejected(payload: java.util.Map[String, Object]): Unit =
    val context = GraphQLContext.newContext().build()
    // the session is null: the interceptor keeps nothing in it
    val ack = Mono.from(interceptor.onConnectionInit(payload, null, context))
    assertEquals(HttpStatus.UNAUTHORIZED, assertThrows(classOf[HttpStatusException], () => ack.block()).getStatus)
    assertFalse(context.hasKey(PRINCIPAL_CONTEXT_KEY))

/** Validates the tokens of the example. */
@Singleton
@Requires(property = "spec.name", value = "TokenInterceptorTest")
class KnownTokens(tokens: Tokens) extends TokenValidator:

  override def validate(token: String): Publisher[Authentication] =
    val authentication =
      for user <- tokens.user(token); roles <- tokens.roles(token)
      yield Authentication.build(user, roles.asJava)
    Mono.justOrEmpty(authentication.orNull)
