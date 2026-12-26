package io.micronaut.graphql.docs

// tag::imports[]
import graphql.GraphQL
import graphql.schema.DataFetcher
import graphql.schema.idl.{RuntimeWiring, SchemaGenerator, SchemaParser, TypeDefinitionRegistry, TypeRuntimeWiring}
import io.micronaut.context.annotation.{Bean, Factory, Replaces, Requires}
import io.micronaut.core.io.ResourceResolver
import io.micronaut.graphql.GraphQLUploadScalar
import io.micronaut.http.MediaType
import io.micronaut.http.multipart.CompletedFileUpload
import jakarta.inject.Singleton

import java.io.{InputStream, InputStreamReader}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.concurrent.ConcurrentHashMap
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.Using
// end::imports[]

/** Builds the `GraphQL` bean of the example of multipart uploads, which wires the `Upload` scalar. */
@Factory
@Requires(property = "spec.name", value = "UploadTest")
class UploadFactory:

  /** The content type and the content of each file stored, by file name. */
  val stored = ConcurrentHashMap[String, String]()

  @Bean
  @Singleton
  @Replaces(value = classOf[GraphQL], factory = classOf[GraphQLFactory])
  def graphQL(resourceResolver: ResourceResolver): GraphQL =
    val typeRegistry = TypeDefinitionRegistry()
    for schema <- List("classpath:schema.graphqls", "classpath:upload.graphqls") do
      val reader = InputStreamReader(resourceResolver.getResourceAsStream(schema).orElseThrow(), UTF_8)
      typeRegistry.merge(Using.resource(reader)(SchemaParser().parse(_)))

    // tag::wiring[]
    val upload: DataFetcher[Boolean] = env =>
      val input = env.getArgument[java.util.Map[String, java.util.List[CompletedFileUpload]]]("input")
      for file <- input.get("files").asScala do
        Using.resource(file.getInputStream)(store(file.getFilename, file.getContentType.toScala, _))
      true

    val runtimeWiring = RuntimeWiring.newRuntimeWiring()
      .scalar(GraphQLUploadScalar.UPLOAD)
      .`type`(TypeRuntimeWiring.newTypeWiring("Mutation").dataFetcher("upload", upload))
      .build()
    // end::wiring[]

    GraphQL.newGraphQL(SchemaGenerator().makeExecutableSchema(typeRegistry, runtimeWiring)).build()

  private def store(name: String, contentType: Option[MediaType], content: InputStream): Unit =
    stored.put(name, s"${contentType.map(_.getName).getOrElse("")}:${String(content.readAllBytes(), UTF_8)}")
