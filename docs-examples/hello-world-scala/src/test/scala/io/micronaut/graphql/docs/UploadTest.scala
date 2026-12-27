package io.micronaut.graphql.docs

import io.micronaut.context.annotation.Property
import io.micronaut.http.client.HttpClient
import io.micronaut.http.client.annotation.Client
import io.micronaut.http.client.multipart.MultipartBody
import io.micronaut.http.{HttpRequest, MediaType}
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.nio.charset.StandardCharsets.UTF_8

@MicronautTest
@Property(name = "spec.name", value = "UploadTest")
@Property(name = "graphql.http.multipart.enabled", value = "true")
class UploadTest @Inject() (@Client("/") client: HttpClient, uploads: UploadFactory):

  @Test
  def aMultipartRequestUploadsAFile(): Unit =
    val query = "mutation ($input: UploadInput!) { upload(input: $input) }"
    val body = MultipartBody.builder()
      .addPart("operations", s"""{"query":"$query","variables":{"input":{"files":[null]}}}""")
      .addPart("map", """{"0":["variables.input.files.0"]}""")
      .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "hello".getBytes(UTF_8))
      .build()

    val response = client.toBlocking.retrieve(HttpRequest.POST("/graphql", body)
      .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
      .header("GraphQL-Require-Preflight", "true"))

    assertEquals("""{"data":{"upload":true}}""", response)
    assertEquals("text/plain:hello", uploads.stored.get("upload.txt"))
