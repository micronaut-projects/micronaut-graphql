package io.micronaut.graphql.docs

import graphql.ExecutionResult
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.{GraphQLInterceptor, GraphQLRequest}
import jakarta.inject.Singleton

import java.util.concurrent.CompletionStage
import scala.jdk.OptionConverters.*

/** Records the headers of the last request that BookHttpTest sends, as the server receives them. */
@Requires(property = "spec.name", value = "BookHttpTest")
@Singleton
class HeaderRecorder extends GraphQLInterceptor:

  private val names = Seq("X-Request-Id", "Accept-Language")

  @volatile private var seen = Map.empty[String, String]

  def headers: Map[String, String] = seen

  override def intercept(request: GraphQLRequest, chain: GraphQLInterceptor.Chain): CompletionStage[ExecutionResult] =
    seen = Option(request.getHttpRequest).fold(Map.empty) { httpRequest =>
      names.flatMap(name => httpRequest.getHeaders.findFirst(name).toScala.map(name -> _)).toMap
    }
    chain.proceed(request)
