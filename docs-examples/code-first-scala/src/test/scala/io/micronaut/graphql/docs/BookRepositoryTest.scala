package io.micronaut.graphql.docs

import io.micronaut.data.model.Pageable
import org.junit.jupiter.api.Assertions.{assertEquals, assertTrue}
import org.junit.jupiter.api.Test

import java.util.concurrent.{ConcurrentHashMap, CountDownLatch, Executors, TimeUnit}
import scala.util.Using

class BookRepositoryTest:

  @Test
  def aPageFarPastTheEndIsEmpty(): Unit =
    // the offset of this page does not fit in an Int
    assertTrue(BookRepository().findAll(Pageable.from(Int.MaxValue, 10)).getContent.isEmpty)

  @Test
  def concurrentSavesGetDistinctIds(): Unit =
    val repository = BookRepository()
    val ids = ConcurrentHashMap.newKeySet[String]()
    val start = CountDownLatch(1)
    val saves = 200
    Using.resource(Executors.newFixedThreadPool(8)) { executor =>
      for _ <- 1 to saves do
        executor.execute { () =>
          start.await()
          ids.add(repository.save("Book", null).id)
        }
      start.countDown()
      executor.shutdown()
      assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
    }
    assertEquals(saves, ids.size)
