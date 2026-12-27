package io.micronaut.graphql.docs

// tag::imports[]
import graphql.GraphQLContext
import io.micronaut.graphql.GraphQLRequest
import io.micronaut.graphql.security.GraphQLRolesResolver
import io.micronaut.graphql.ws.GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY
import io.micronaut.security.authentication.Authentication
import jakarta.inject.Singleton
import org.jspecify.annotations.Nullable

import java.util.Collection
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
// end::imports[]

// tag::clazz[]
@Singleton
class TokenRolesResolver(tokens: Tokens) extends GraphQLRolesResolver:

  @Nullable
  override def roles(request: GraphQLRequest, context: GraphQLContext): Collection[String] =
    val payload = Option(context.get[java.util.Map[String, Object]](CONNECTION_INIT_PAYLOAD_CONTEXT_KEY))
    payload.map(_.get("token")) match
      case Some(token: String) => tokens.roles(token).map(_.asJava).orNull // <1>
      case _ =>
        Option(request.getHttpRequest)
          .flatMap(_.getUserPrincipal(classOf[Authentication]).toScala)
          .map(_.getRoles)
          .orNull
// end::clazz[]
