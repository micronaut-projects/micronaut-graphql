package io.micronaut.graphql.docs

// tag::imports[]
import graphql.GraphQLContext
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import io.micronaut.security.authentication.Authentication
import io.micronaut.websocket.WebSocketSession
import jakarta.inject.Singleton
import org.reactivestreams.Publisher
import reactor.core.publisher.Mono
// end::imports[]

@Requires(property = "spec.name", value = "TokenInterceptorTest")
// tag::clazz[]
@Singleton
class TokenInterceptor(validator: TokenValidator) extends GraphQLWsConnectionInterceptor:

  override def onConnectionInit(
    payload: java.util.Map[String, Object],
    session: WebSocketSession,
    context: GraphQLContext
  ): Publisher[java.util.Map[String, Object]] =
    val authenticated = payload.get("token") match
      case token: String => Mono.from(validator.validate(token)) // <1>
      case _ => Mono.empty[Authentication]
    authenticated
      .switchIfEmpty(Mono.error(HttpStatusException(HttpStatus.UNAUTHORIZED, "Invalid token"))) // <2>
      .doOnNext(authentication => context.put(PRINCIPAL_CONTEXT_KEY, authentication)) // <3>
      .thenReturn(java.util.Map.of()) // <4>
// end::clazz[]
