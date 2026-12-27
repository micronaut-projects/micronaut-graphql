package io.micronaut.graphql.docs

// tag::clazz[]
import io.micronaut.http.client.DefaultHttpClientConfiguration
import jakarta.inject.Singleton

import java.time.Duration

@Singleton
class BranchClientConfiguration extends DefaultHttpClientConfiguration:
  setReadTimeout(Duration.ofSeconds(30))
// end::clazz[]
