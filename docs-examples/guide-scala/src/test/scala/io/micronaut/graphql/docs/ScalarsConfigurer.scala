package io.micronaut.graphql.docs

// tag::imports[]
import graphql.scalars.ExtendedScalars
import graphql.schema.idl.RuntimeWiring
import io.micronaut.graphql.binding.RuntimeWiringConfigurer
import jakarta.inject.Singleton
// end::imports[]

// tag::clazz[]
@Singleton
class ScalarsConfigurer extends RuntimeWiringConfigurer:

  override def configure(builder: RuntimeWiring.Builder): Unit =
    builder.scalar(ExtendedScalars.Url)
// end::clazz[]
