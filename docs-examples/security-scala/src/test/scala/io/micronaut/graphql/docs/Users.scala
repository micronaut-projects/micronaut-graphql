package io.micronaut.graphql.docs

import io.micronaut.http.HttpRequest
import io.micronaut.security.authentication.provider.HttpRequestAuthenticationProvider
import io.micronaut.security.authentication.{AuthenticationFailureReason, AuthenticationRequest, AuthenticationResponse}
import jakarta.inject.Singleton

import scala.jdk.CollectionConverters.*

/** Two users, for the example: alice, a user, and root, an administrator. */
@Singleton
class Users[B] extends HttpRequestAuthenticationProvider[B]:

  private val rolesByUser = Map("alice" -> Seq("USER"), "root" -> Seq("ADMIN"))

  override def authenticate(
    request: HttpRequest[B],
    authenticationRequest: AuthenticationRequest[String, String]
  ): AuthenticationResponse =
    val user = authenticationRequest.getIdentity
    rolesByUser.get(user).filter(_ => authenticationRequest.getSecret == "secret") match
      case Some(roles) => AuthenticationResponse.success(user, roles.asJava)
      case None => AuthenticationResponse.failure(AuthenticationFailureReason.CREDENTIALS_DO_NOT_MATCH)
