package io.micronaut.graphql.docs

import io.micronaut.security.authentication.Authentication
import org.jspecify.annotations.Nullable
import org.reactivestreams.Publisher

/** Validates the token of a graphql-ws connection, giving its user. */
trait TokenValidator:

  def validate(@Nullable token: String): Publisher[Authentication]
