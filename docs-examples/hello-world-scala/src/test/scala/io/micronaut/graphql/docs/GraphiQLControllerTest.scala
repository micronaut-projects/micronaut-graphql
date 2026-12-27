package io.micronaut.graphql.docs

import io.micronaut.context.BeanContext
import io.micronaut.graphql.GraphiQLController
import io.micronaut.test.extensions.junit5.annotation.MicronautTest
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import scala.compiletime.uninitialized

@MicronautTest(startApplication = false)
class GraphiQLControllerTest:

  @Inject
  var beanContext: BeanContext = uninitialized

  @Test
  def beanOfTypeGraphiQLControllerExists(): Unit =
    assertTrue(beanContext.containsBean(classOf[GraphiQLController]))
