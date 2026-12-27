package io.micronaut.graphql.docs

// tag::clazz[]
import io.micronaut.http.annotation.FilterMatcher

import scala.annotation.StaticAnnotation

@FilterMatcher // <1>
class Branch extends StaticAnnotation
// end::clazz[]
