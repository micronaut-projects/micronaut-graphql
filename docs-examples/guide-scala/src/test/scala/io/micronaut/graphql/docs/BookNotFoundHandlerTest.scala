package io.micronaut.graphql.docs

import io.micronaut.context.annotation.Property
import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Test

@MicronautTest
@Property(name = "spec.name", value = "BookNotFoundHandlerTest")
class BookNotFoundHandlerTest @Inject() (tester: GraphQLTester):

  @Test
  def theHandlerReportsTheErrorWithThePathOfTheField(): Unit =
    tester.document("""mutation { updateBook(id: "9", patch: {pages: 1}) { title } }""")
      .execute()
      .errors()
      .expect(error => error.message == "No such book: 9"
        && error.path == java.util.List.of("updateBook")
        && !error.locations.isEmpty
        && error.classification == "DataFetchingException")
      .verify()
