package io.micronaut.graphql.docs

import io.micronaut.context.annotation.Property
import org.junit.jupiter.api.Assertions.assertEquals

// tag::imports[]
import io.micronaut.graphql.test.{GraphQLTester, HttpGraphQLTransport}
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.json.JsonMapper
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Test
// end::imports[]

@Property(name = "spec.name", value = "BookHttpTest")
// tag::clazz[]
@MicronautTest
class BookHttpTest @Inject() (@Client("/") client: HttpClient, jsonMapper: JsonMapper):

  @Test
  def books(): Unit =
    val tester = GraphQLTester.create(HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)
    tester.document("{ books { title } }").executeAndVerify()
  // end::clazz[]

  // tag::headers[]
  @Test
  def booksWithHeaders(): Unit =
    val tester = GraphQLTester.create(HttpGraphQLTransport(client, "/graphql", jsonMapper), jsonMapper)
    tester.document("{ books { title } }")
      .header("X-Request-Id", "123")
      .headers(java.util.Map.of("Accept-Language", "en"))
      .executeAndVerify()
  // end::headers[]

  @Test
  def theHeadersReachTheServer(recorder: HeaderRecorder): Unit =
    booksWithHeaders()
    assertEquals(Map("X-Request-Id" -> "123", "Accept-Language" -> "en"), recorder.headers)
