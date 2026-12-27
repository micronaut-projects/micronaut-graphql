package io.micronaut.graphql.docs

import io.micronaut.runtime.Micronaut

object Application:

  def main(args: Array[String]): Unit =
    Micronaut.run(classOf[Application], args*)

class Application
