package io.micronaut.graphql.docs

/** A store of documents, such as a table of a database. */
trait DocumentRepository:

  def findBody(id: String): Option[String]
