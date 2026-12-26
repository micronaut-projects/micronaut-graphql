package io.micronaut.graphql.docs

import io.micronaut.context.annotation.{Property, Requires}
import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.{Inject, Singleton}
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "DatabaseDocumentStoreTest")
@Property(name = "graphql.persisted-documents.enabled", value = "true")
class DatabaseDocumentStoreTest @Inject() (@Client("/") client: HttpClient):

  @Test
  def aDocumentIsFoundInTheStore(): Unit =
    val request = HttpRequest.POST("/graphql", java.util.Map.of("documentId", "first-book"))
    val response = client.toBlocking.retrieve(request)
    assertTrue(response.contains("Excession"), response)

@Singleton
@Requires(property = "spec.name", value = "DatabaseDocumentStoreTest")
class InMemoryDocuments extends DocumentRepository:

  private val documents = Map("first-book" -> "{ books(first: 1) { title } }")

  override def findBody(id: String): Option[String] = documents.get(id)
