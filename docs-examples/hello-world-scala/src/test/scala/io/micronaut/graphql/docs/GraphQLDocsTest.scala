package io.micronaut.graphql.docs

import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
class GraphQLDocsTest @Inject() (@Client("/") client: HttpClient):

  @Test
  def graphQlWorksAsExpected(): Unit =
    assertEquals("""{"data":{"hello":"Hello World!"}}""", query("{ hello }"))
    assertEquals("""{"data":{"hello":"Hello Ada!"}}""", query("""{ hello(name: "Ada") }"""))

  private def query(document: String): String =
    val request = HttpRequest.GET[Any]("/graphql")
    request.getParameters.add("query", document)
    client.toBlocking.retrieve(request)
