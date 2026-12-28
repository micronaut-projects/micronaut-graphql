// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { PersistedDocumentStore } from "java:io.micronaut.graphql.persisted";
import { Singleton } from "java:jakarta.inject";
import { CompletableFuture } from "java:java.util.concurrent";
import type { JavaFuture } from "micronaut";
import { DocumentRepository } from "./DocumentRepository";
// end::imports[]

@Requires({ property: "spec.name", value: "DatabaseDocumentStoreTest" })
// tag::clazz[]
@Singleton
export class DatabaseDocumentStore implements PersistedDocumentStore.Required {

    constructor(private readonly repository: DocumentRepository) {
    }

    find(id: string): JavaFuture<string | null> {
        const found = new CompletableFuture<string | null>();
        this.repository.findBody(id).then(
            body => found.complete(body),
            error => found.completeExceptionally(error));
        return found.toCompletableFuture();
    }
}
// end::clazz[]
