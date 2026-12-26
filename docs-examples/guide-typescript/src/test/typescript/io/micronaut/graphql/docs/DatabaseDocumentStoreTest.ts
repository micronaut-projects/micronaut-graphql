import { Property, Requires } from "java:io.micronaut.context.annotation";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { DocumentRepository } from "./DocumentRepository";

@MicronautTest
@Property({ name: "spec.name", value: "DatabaseDocumentStoreTest" })
@Property({ name: "graphql.persisted-documents.enabled", value: "true" })
export class DatabaseDocumentStoreTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async aDocumentIsFoundInTheStore(): Promise<void> {
        const response = await this.client.retrieve(HttpRequest.POST("/graphql", { documentId: "first-book" }));
        Assertions.assertTrue(response!.includes("Excession"), response);
    }
}

@Singleton
@Requires({ property: "spec.name", value: "DatabaseDocumentStoreTest" })
export class InMemoryDocuments implements DocumentRepository {
    private readonly documents = new Map([["first-book", "{ books(first: 1) { title } }"]]);

    async findBody(id: string): Promise<string | null> {
        return this.documents.get(id) ?? null;
    }
}
