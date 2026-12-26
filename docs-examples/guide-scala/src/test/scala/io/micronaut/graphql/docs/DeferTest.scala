package io.micronaut.graphql.docs

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.exceptions.HttpClientResponseException
import io.micronaut.http.{HttpHeaders, HttpRequest, HttpStatus}
import io.micronaut.json.JsonMapper
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.{assertEquals, assertThrows, assertTrue}
import org.junit.jupiter.api.Test

import java.nio.charset.StandardCharsets.UTF_8

@MicronautTest
@Property(name = "graphql.execution.incremental.enabled", value = "true")
class DeferTest @Inject() (tester: GraphQLTester, @Client("/") client: HttpClient, jsonMapper: JsonMapper):

  private val query = """{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }"""
  private val delimiter = "\r\n---\r\n"
  private val closeDelimiter = "\r\n-----\r\n"
  private val partHeaders = "Content-Type: application/json; charset=utf-8\r\n\r\n"

  private val deferredPayload =
    """{"incremental": [{"path": ["book"], "label": "author", "data": {"author": {"name": "Iain M. Banks"}}}],
      | "hasNext": false}""".stripMargin

  @Test
  def deferredAuthor(): Unit =
    // tag::defer[]
    val responses = tester
      .document("""{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }""")
      .executeIncremental() // <1>
      .take(2)
    responses.get(0).path("book.title").entity(classOf[String]).isEqualTo("Excession") // <2>
    val payload = responses.get(1).toMap // <3>
    // end::defer[]
    assertEquals(json(deferredPayload), payload)

  @Test
  def multipartResponse(): Unit =
    val request = HttpRequest.POST("/graphql", java.util.Map.of("query", query))
      .header(HttpHeaders.ACCEPT, "multipart/mixed;deferSpec=20220824, application/json")
    val response = client.toBlocking.exchange(request, classOf[Array[Byte]])
    val body = String(response.body, UTF_8)
    assertEquals("multipart/mixed; boundary=\"-\"; deferSpec=20220824", response.header(HttpHeaders.CONTENT_TYPE))
    // the framing: a delimiter line before each part, and the close delimiter line after the last
    assertTrue(body.startsWith(delimiter), body)
    assertTrue(body.endsWith(closeDelimiter), body)
    val parts = body.stripPrefix(delimiter).stripSuffix(closeDelimiter).split(delimiter)
    assertEquals(2, parts.length, body)
    parts.foreach(part => assertTrue(part.startsWith(partHeaders), part))
    // the JSON of each part, as objects
    assertEquals(
      Seq("""{"data": {"book": {"title": "Excession"}}, "hasNext": true}""", deferredPayload).map(json),
      parts.toSeq.map(part => json(part.stripPrefix(partHeaders)))
    )

  @Test
  def refusedWithoutMultipart(): Unit =
    val request = HttpRequest.POST("/graphql", java.util.Map.of("query", query))
      .header(HttpHeaders.ACCEPT, "application/json")
    val e = assertThrows(
      classOf[HttpClientResponseException], () => client.toBlocking.exchange(request, classOf[String]))
    assertEquals(HttpStatus.NOT_ACCEPTABLE, e.getStatus)

  private def json(text: String): java.util.Map[?, ?] = jsonMapper.readValue(text, classOf[java.util.Map[?, ?]])
