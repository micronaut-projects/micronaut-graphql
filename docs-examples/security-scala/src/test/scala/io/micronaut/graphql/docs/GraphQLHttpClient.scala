package io.micronaut.graphql.docs

import io.micronaut.http.HttpRequest
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import jakarta.inject.Singleton

/** Runs documents over HTTP for the tests, as a user if one is given. */
@Singleton
class GraphQLHttpClient(@Client("/") client: HttpClient):

  def query(document: String, user: Option[String] = None): String =
    val request = HttpRequest.POST("/graphql", java.util.Map.of("query", document))
    user.foreach(request.basicAuth(_, "secret"))
    client.toBlocking.retrieve(request)
