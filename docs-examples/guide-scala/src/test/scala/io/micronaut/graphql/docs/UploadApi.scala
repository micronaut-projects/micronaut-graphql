package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.graphql.annotation.{GraphQLApi, Mutation}
import io.micronaut.http.MediaType

import java.io.InputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.Using
// end::imports[]

// tag::clazz[]
@GraphQLApi
class UploadApi:
  // end::clazz[]

  /** The content type and the content of each file stored, by file name. */
  val stored = ConcurrentHashMap[String, String]()

  // tag::clazz[]
  @Mutation
  def upload(input: UploadInput): Boolean =
    for file <- input.files.asScala do
      Using.resource(file.getInputStream)(store(file.getFilename, file.getContentType.toScala, _))
    true
  // end::clazz[]

  private def store(name: String, contentType: Option[MediaType], content: InputStream): Unit =
    stored.put(name, s"${contentType.map(_.getName).getOrElse("")}:${String(content.readAllBytes(), UTF_8)}")
