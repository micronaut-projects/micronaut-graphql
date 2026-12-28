package io.micronaut.graphql.docs

import io.micronaut.http.annotation.{Body, Controller, Post}

/** A service whose `DateTime` is a number of seconds: the next edition is a day later. A text fails the request. */
@Controller("/editions/graphql")
class EditionController:

  @Post
  def nextEdition(@Body("variables") variables: java.util.Map[String, Object]): java.util.Map[String, Object] =
    val after = variables.get("after").asInstanceOf[Number].longValue
    java.util.Map.of("data", java.util.Map.of("nextEdition", after + 86_400))
