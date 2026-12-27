package io.micronaut.graphql.docs

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import scala.jdk.CollectionConverters.*

@MicronautTest
@Property(name = "spec.name", value = "BookErrorsTest")
class BookErrorsTest @Inject() (tester: GraphQLTester):

  @Test
  def aMethodTakesTheEnvironmentOfTheFieldThatFailed(): Unit =
    tester.document("""mutation { updateBook(id: "9", patch: {pages: 1}) { title } }""")
      .execute()
      .errors()
      .expect(error => error.message == "No book 9"
        && error.path == java.util.List.of("updateBook")
        && error.classification == "DataFetchingException")
      .verify()

  @Test
  def aMethodReturnsSeveralErrors(): Unit =
    tester.document("{ invalidBook { title } }")
      .execute()
      .errors()
      .satisfy { errors =>
        assertEquals(Seq("The title is blank", "The pages are negative"), errors.asScala.map(_.message).toSeq)
        errors.forEach { error =>
          assertEquals(java.util.List.of("invalidBook"), error.path)
          assertEquals(1, error.locations.size)
        }
      }
