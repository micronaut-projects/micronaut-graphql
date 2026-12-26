package io.micronaut.graphql.docs

import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@MicronautTest
class AccountApiTest @Inject() (client: GraphQLHttpClient):

  @Test
  def anyoneMayQueryHello(): Unit =
    assertTrue(client.query("{ hello }").contains("\"hello\":\"world\""))

  @Test
  def onlyAnAdministratorMayQueryAccounts(): Unit =
    assertTrue(client.query("{ accounts }").contains("UNAUTHORIZED"))
    assertTrue(client.query("{ accounts }", Some("alice")).contains("FORBIDDEN"))
    assertTrue(client.query("{ accounts }", Some("root")).contains("\"accounts\":42"))
