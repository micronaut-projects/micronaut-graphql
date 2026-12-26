import { GraphQLTester } from "java:io.micronaut.graphql.test";
import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { Authentication } from "java:io.micronaut.security.authentication";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Integer, String as JavaString } from "java:java.lang";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
@ExecuteOn(TaskExecutors.BLOCKING)
export class UserApiTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private tester!: GraphQLTester;

    @Test
    async aResolverTakesTheUserOfTheRequest(): Promise<void> {
        const root = await this.query("root", "{ account { owner balance } }");
        Assertions.assertTrue(root.includes('"owner":"root"') && root.includes('"balance":100'), root);
        Assertions.assertTrue((await this.query(null, "{ account { owner } }")).includes("UNAUTHORIZED"));
        Assertions.assertTrue((await this.query(null, "{ greeting }")).includes('"greeting":"Hello"'));
        Assertions.assertTrue((await this.query("alice", "{ greeting }")).includes('"greeting":"Hello alice"'));
    }

    @Test
    async onlyAnAdministratorMayReadTheBalanceOfAnAccount(): Promise<void> {
        const alice = await this.query("alice", "{ account { owner balance } }");
        Assertions.assertTrue(alice.includes('"owner":"alice"') && alice.includes('"balance":null') && alice.includes("FORBIDDEN"), alice);
    }

    @Test
    async aFieldThatTakesTheUserNeedsOne(): Promise<void> {
        Assertions.assertTrue((await this.query("alice", "{ me }")).includes('"me":"alice"'));
        Assertions.assertTrue((await this.query(null, "{ me }")).includes("UNAUTHORIZED"));
    }

    @Test
    theTesterRunsRequestsAsAUser(): void {
        // tag::users[]
        this.tester.document("{ accounts }") // <1>
            .execute()
            .errors()
            .expect(error => error.classification() === "UNAUTHORIZED");

        this.tester.withUser("root", "ADMIN") // <2>
            .document("{ accounts }")
            .execute()
            .path("accounts").entity(Integer).isEqualTo(42);

        this.tester.withUser(Authentication.build("alice", ["USER"])) // <3>
            .document("{ whoami }")
            .execute()
            .path("whoami").entity(JavaString).isEqualTo("alice");
        // end::users[]
    }

    private async query(user: string | null, document: string): Promise<string> {
        const request = HttpRequest.POST("/graphql", { query: document });
        if (user !== null) {
            request.basicAuth(user, "secret");
        }
        return (await this.client.retrieve(request))!;
    }
}
