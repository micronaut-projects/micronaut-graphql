package io.micronaut.graphql.docs

// tag::clazz[]
import io.micronaut.http.MutableHttpRequest
import io.micronaut.http.annotation.{ClientFilter, RequestFilter}

import java.util.concurrent.atomic.AtomicInteger

@Branch
@ClientFilter
class BranchFilter:

  val requests = AtomicInteger()

  @RequestFilter
  def addBranch(request: MutableHttpRequest[?]): Unit =
    requests.incrementAndGet()
    request.header("X-Branch", "central")
// end::clazz[]
