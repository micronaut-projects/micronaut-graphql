package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.{GraphQLApi, Query}
import io.micronaut.security.authentication.Authentication
import org.jspecify.annotations.Nullable

import java.security.Principal
// end::imports[]

/** The fields of the examples of the user of a request. */
@GraphQLApi
class UserApi(accountRepository: AccountRepository):

  // tag::user[]
  @Query
  def account(authentication: Authentication): Account = // <1>
    accountRepository.findByOwner(authentication.getName)

  @Query
  def greeting(@Nullable authentication: Authentication): String = // <2>
    if authentication == null then "Hello" else s"Hello ${authentication.getName}"
  // end::user[]

  // tag::me[]
  @Query
  def me(authentication: Authentication): String = // over graphql-ws, the user of the token that TokenInterceptor validated
    authentication.getName
  // end::me[]

  @Query
  def whoami(principal: Principal): String = principal.getName
