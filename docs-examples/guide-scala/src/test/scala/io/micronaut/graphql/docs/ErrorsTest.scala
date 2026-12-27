package io.micronaut.graphql.docs

import io.micronaut.graphql.test.GraphQLTester
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@MicronautTest
class ErrorsTest @Inject() (tester: GraphQLTester):

  @Test
  def errors(): Unit =
    // tag::errors[]
    tester.document("{ books { title } partial }")
      .execute()
      .errors()
      .expect(error => error.message == "partial failed") // <1>
      .filter(error => error.classification == "DataFetchingException") // <2>
      .path("books").hasValue()

    tester.document("{ nope }")
      .execute()
      .errors()
      .satisfy(errors => assertEquals("ValidationError", errors.get(0).classification)) // <3>

    tester.document("{ books { title } }").executeAndVerify() // <4>
    // end::errors[]

  @Test
  def resolvedError(): Unit =
    tester.document("""mutation { updateBook(id: "9", patch: {pages: 1}) { title } }""")
      .execute()
      .errors()
      .expect(error => error.message == "No such book")
      .verify()
