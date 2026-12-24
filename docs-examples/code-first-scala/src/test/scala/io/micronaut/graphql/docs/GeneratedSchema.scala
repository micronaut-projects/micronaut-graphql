package io.micronaut.graphql.docs

import java.nio.charset.StandardCharsets.UTF_8
import scala.util.Using

/** The schema that the processor generated for this module. */
object GeneratedSchema:

  lazy val sdl: String =
    val resource = "META-INF/micronaut/graphql/generated/codeFirst/schema.graphqls"
    Using.resource(getClass.getClassLoader.getResourceAsStream(resource))(in => String(in.readAllBytes(), UTF_8))
