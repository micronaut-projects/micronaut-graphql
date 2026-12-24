package io.micronaut.graphql.docs

import jakarta.inject.Singleton

/** The accounts of the example. */
@Singleton
class AccountRepository:

  def count: Int = 42

  def findByOwner(owner: String): Account = Account(owner, 100)
