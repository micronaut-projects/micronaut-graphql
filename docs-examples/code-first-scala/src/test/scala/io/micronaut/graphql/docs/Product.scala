package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.{GraphQLDirective, GraphQLId}
import org.jspecify.annotations.NonNull
// end::imports[]

// tag::clazz[]
@Introspected
@GraphQLDirective("@key(fields: \"id\")")
case class Product(@GraphQLId @NonNull id: String, @NonNull name: String)
// end::clazz[]
