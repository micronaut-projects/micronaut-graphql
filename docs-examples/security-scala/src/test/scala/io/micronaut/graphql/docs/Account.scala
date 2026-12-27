package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.core.annotation.Introspected
import jakarta.annotation.security.RolesAllowed
import org.jspecify.annotations.Nullable

import scala.annotation.meta.getter
// end::imports[]

// tag::clazz[]
@Introspected
case class Account(owner: String, @Nullable @(RolesAllowed @getter)(Array("ADMIN")) balance: Integer) // <1>
// end::clazz[]
