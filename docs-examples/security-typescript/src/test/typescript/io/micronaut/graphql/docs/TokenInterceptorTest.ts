import { GraphQLContext } from "java:graphql";
import { Property, Requires } from "java:io.micronaut.context.annotation";
import { GraphQLWsConnectionInterceptor } from "java:io.micronaut.graphql.ws";
import { HttpStatus } from "java:io.micronaut.http";
import { HttpStatusException } from "java:io.micronaut.http.exceptions";
import { EmbeddedServer } from "java:io.micronaut.runtime.server";
import { Authentication } from "java:io.micronaut.security.authentication";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject, Singleton } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { operation } from "./operations";
import { Tokens } from "./Tokens";
import { TokenValidator } from "./TokenValidator";

@Property({ name: "spec.name", value: "TokenInterceptorTest" })
@Property({ name: "micronaut.netty.event-loops.default.num-threads", value: "1" })
@MicronautTest
export class TokenInterceptorTest {

    @Inject
    private server!: EmbeddedServer;

    @Test
    async theUserOfTheOperationsOfAConnectionIsThatOfItsToken(): Promise<void> {
        Assertions.assertTrue((await operation(this.server, "token-alice", "{ me }")).includes('"me":"alice"'));
        Assertions.assertTrue((await operation(this.server, "token-root", "{ me accounts }")).includes('"accounts":42'));
    }

    @Test
    async aConnectionWithAnUnknownTokenIsRejected(): Promise<void> {
        const context = GraphQLContext.newContext().build();
        const interceptor = this.server.getApplicationContext().getBean(GraphQLWsConnectionInterceptor);
        let status: HttpStatus | null = null;
        try {
            // the session is null: the interceptor keeps nothing in it
            for await (const _ of interceptor.onConnectionInit({ token: "nope" }, null!, context)) {
                Assertions.fail("the connection was accepted");
            }
        } catch (e) {
            if (!(e instanceof HttpStatusException)) {
                throw e;
            }
            status = e.getStatus();
        }
        Assertions.assertEquals(HttpStatus.UNAUTHORIZED, status);
        Assertions.assertFalse(context.hasKey(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY));
    }
}

@Singleton
@Requires({ property: "spec.name", value: "TokenInterceptorTest" })
export class KnownTokens implements TokenValidator {

    constructor(private readonly tokens: Tokens) {
    }

    async validate(token: string): Promise<Authentication | null> {
        const user = this.tokens.user(token);
        return user === null ? null : Authentication.build(user, this.tokens.roles(token) ?? []);
    }
}
