import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class AccountApiTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async anyoneMayQueryHello(): Promise<void> {
        Assertions.assertTrue((await this.query(null, "{ hello }")).includes('"hello":"world"'));
    }

    @Test
    async onlyAnAdministratorMayQueryAccounts(): Promise<void> {
        Assertions.assertTrue((await this.query(null, "{ accounts }")).includes("UNAUTHORIZED"));
        Assertions.assertTrue((await this.query("alice", "{ accounts }")).includes("FORBIDDEN"));
        Assertions.assertTrue((await this.query("root", "{ accounts }")).includes('"accounts":42'));
    }

    private async query(user: string | null, document: string): Promise<string> {
        const request = HttpRequest.POST("/graphql", { query: document });
        if (user !== null) {
            request.basicAuth(user, "secret");
        }
        return (await this.client.retrieve(request))!;
    }
}
