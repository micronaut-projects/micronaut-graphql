package io.micronaut.graphql.docs

import io.micronaut.graphql.docs.GraphQLWsTestClient.operation
import io.micronaut.runtime.server.EmbeddedServer
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@MicronautTest
class TokenRolesResolverTest @Inject() (server: EmbeddedServer):

  @Test
  def aGraphQLWsConnectionHasTheRolesOfTheTokenOfItsConnectionInitMessage(): Unit =
    assertTrue(operation(server, "token-root", "{ accounts }").contains("\"accounts\":42"))
    assertTrue(operation(server, "token-alice", "{ accounts }").contains("FORBIDDEN"))
    assertTrue(operation(server, "token-unknown", "{ accounts }").contains("UNAUTHORIZED"))
