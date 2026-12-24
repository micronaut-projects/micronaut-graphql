package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.{GraphQLApi, Query}
import io.micronaut.security.annotation.Secured
import io.micronaut.security.rules.SecurityRule
import jakarta.annotation.security.RolesAllowed
import org.jspecify.annotations.Nullable
// end::imports[]

// tag::clazz[]
@GraphQLApi
@Secured(Array(SecurityRule.IS_AUTHENTICATED)) // <1>
class AccountApi(accountRepository: AccountRepository):

  @Query
  @Secured(Array(SecurityRule.IS_ANONYMOUS)) // <2>
  def hello(): String = "world"

  @Query
  @RolesAllowed(Array("ADMIN")) // <3>
  @Nullable
  def accounts(): Integer = accountRepository.count
// end::clazz[]
