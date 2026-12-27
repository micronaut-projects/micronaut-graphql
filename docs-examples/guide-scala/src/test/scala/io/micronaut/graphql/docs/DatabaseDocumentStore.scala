package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.context.annotation.Requires
import io.micronaut.graphql.persisted.PersistedDocumentStore
import io.micronaut.scheduling.TaskExecutors
import jakarta.inject.{Named, Singleton}

import java.util.concurrent.{CompletableFuture, CompletionStage, ExecutorService}
// end::imports[]

@Requires(property = "spec.name", value = "DatabaseDocumentStoreTest")
// tag::clazz[]
@Singleton
class DatabaseDocumentStore(
  repository: DocumentRepository,
  @Named(TaskExecutors.BLOCKING) blocking: ExecutorService
) extends PersistedDocumentStore:

  override def find(id: String): CompletionStage[String] =
    CompletableFuture.supplyAsync(() => repository.findBody(id).orNull, blocking)
// end::clazz[]
