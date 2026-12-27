package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.client.test.GraphQLStubServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import scala.util.Using
// end::imports[]

// tag::clazz[]
class LibraryClientStubTest:

  @Test
  def aBookOfAStubService(): Unit =
    Using.Manager { use =>
      val stub = use(GraphQLStubServer.start()) // <1>
      val context = use(ApplicationContext.run(
        java.util.Map.of[String, Object]("micronaut.http.services.library.url", stub.uri.toString))) // <2>
      stub.on("BookById").thenData(
        """{"book": {"id": "1", "title": "Excession", "pages": 451}}""") // <3>

      val client = context.getBean(classOf[LibraryClient])

      assertEquals("Excession", client.bookById("1").title)
      assertEquals(java.util.Map.of("id", "1"), stub.requests.get(0).variables) // <4>
    }.get
// end::clazz[]
