import { Property } from "java:io.micronaut.context.annotation";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { operation } from "./operations";

@Property({ name: "micronaut.netty.event-loops.default.num-threads", value: "1" })
@MicronautTest
export class TokenRolesResolverTest {

    @Inject
    private server!: EmbeddedServer;

    @Test
    async aGraphQLWsConnectionHasTheRolesOfTheTokenOfItsConnectionInitMessage(): Promise<void> {
        Assertions.assertTrue((await operation(this.server, "token-root", "{ accounts }")).includes('"accounts":42'));
        Assertions.assertTrue((await operation(this.server, "token-alice", "{ accounts }")).includes("FORBIDDEN"));
        Assertions.assertTrue((await operation(this.server, "token-unknown", "{ accounts }")).includes("UNAUTHORIZED"));
    }
}
