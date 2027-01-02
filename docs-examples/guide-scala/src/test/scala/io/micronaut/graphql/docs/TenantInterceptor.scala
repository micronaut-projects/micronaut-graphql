package io.micronaut.graphql.docs

// tag::imports[]
import graphql.ExecutionResult
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.{GraphQLInterceptor, GraphQLRequest}
import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import jakarta.inject.Singleton

import java.util.concurrent.CompletionStage
// end::imports[]

@Requires(property = "spec.name", value = "TenantInterceptorTest")
// tag::clazz[]
@Singleton
class TenantInterceptor extends GraphQLInterceptor:

  override def intercept(request: GraphQLRequest, chain: GraphQLInterceptor.Chain): CompletionStage[ExecutionResult] =
    val tenant = Option(request.getExtensions.get("tenant"))
      .getOrElse(throw HttpStatusException(HttpStatus.BAD_REQUEST, "A tenant is required"))
    request.configureExecutionInput(input => input.graphQLContext(java.util.Map.of("tenant", tenant)))
    chain.proceed(request)
// end::clazz[]
