package io.micronaut.graphql.docs

import jakarta.inject.Singleton

/** The tokens of the example, which a graphql-ws client sends in its connection_init payload. */
@Singleton
class Tokens:

  private val rolesByToken = Map("token-root" -> Seq("ADMIN"), "token-alice" -> Seq("USER"))
  private val users = Map("token-root" -> "root", "token-alice" -> "alice")

  def roles(token: String): Option[Seq[String]] = rolesByToken.get(token)

  /** Returns the name of the user whose token it is, if any. */
  def user(token: String): Option[String] = users.get(token)
