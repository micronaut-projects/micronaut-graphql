package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.data.model.{Page, Pageable}
import jakarta.inject.Singleton

import java.time.LocalDate
import java.util.concurrent.atomic.AtomicReference
import scala.jdk.CollectionConverters.*
// end::imports[]

// tag::clazz[]
/** The books of the examples, in memory, as a Micronaut Data repository would give them. */
@Singleton
class BookRepository:

  private val books = AtomicReference(Vector(
    Book("1", "Excession", Genre.SCIENCE_FICTION, LocalDate.of(1996, 1, 1), 120_000),
    Book("2", "Wolf Hall", Genre.HISTORY, LocalDate.of(2009, 4, 30), 900_000),
    Book("3", "Ancillary Justice", Genre.SCIENCE_FICTION, LocalDate.of(2013, 10, 1), 300_000)
  ))

  def findAll(): Seq[Book] = books.get

  def findById(id: String): Option[Book] = books.get.find(_.id == id)

  def findAll(pageable: Pageable): Page[Book] =
    val all = books.get
    val offset = pageable.getOffset
    // a cursor past the end gives an empty page
    val content = if offset < all.size then all.slice(offset.toInt, offset.toInt + pageable.getSize) else Vector.empty
    Page.of(content.asJava, pageable, all.size.toLong)

  def save(title: String, genre: Genre): Book =
    books.updateAndGet(all => all :+ Book(s"${all.size + 1}", title, genre, null, 0)).last
// end::clazz[]
