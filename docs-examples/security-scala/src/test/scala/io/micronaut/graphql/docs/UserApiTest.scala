package io.micronaut.graphql.docs

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.security.authentication.Authentication
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@MicronautTest
class UserApiTest @Inject() (client: GraphQLHttpClient, tester: GraphQLTester):

  @Test
  def aResolverTakesTheUserOfTheRequest(): Unit =
    val root = client.query("{ account { owner balance } }", Some("root"))
    assertTrue(root.contains("\"owner\":\"root\"") && root.contains("\"balance\":100"), root)
    assertTrue(client.query("{ account { owner } }").contains("UNAUTHORIZED"))
    assertTrue(client.query("{ greeting }").contains("\"greeting\":\"Hello\""))
    assertTrue(client.query("{ greeting }", Some("alice")).contains("\"greeting\":\"Hello alice\""))

  @Test
  def onlyAnAdministratorMayReadTheBalanceOfAnAccount(): Unit =
    val alice = client.query("{ account { owner balance } }", Some("alice"))
    assertTrue(alice.contains("\"owner\":\"alice\""), alice)
    assertTrue(alice.contains("\"balance\":null") && alice.contains("FORBIDDEN"), alice)

  @Test
  def aFieldThatTakesTheUserNeedsOne(): Unit =
    assertTrue(client.query("{ me }", Some("alice")).contains("\"me\":\"alice\""))
    assertTrue(client.query("{ me }").contains("UNAUTHORIZED"))

  @Test
  def theTesterRunsRequestsAsAUser(): Unit =
    // tag::users[]
    tester.document("{ accounts }") // <1>
      .execute()
      .errors()
      .expect(error => error.classification == "UNAUTHORIZED")

    tester.withUser("root", "ADMIN") // <2>
      .document("{ accounts }")
      .execute()
      .path("accounts").entity(classOf[Integer]).isEqualTo(42)

    tester.withUser(Authentication.build("alice", java.util.List.of("USER"))) // <3>
      .document("{ whoami }")
      .execute()
      .path("whoami").entity(classOf[String]).isEqualTo("alice")
    // end::users[]
