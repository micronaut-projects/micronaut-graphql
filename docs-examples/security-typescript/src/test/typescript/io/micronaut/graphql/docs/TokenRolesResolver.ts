// tag::imports[]
import { GraphQLContext } from "java:graphql";
import { GraphQLRequest } from "java:io.micronaut.graphql";
import { GraphQLRolesResolver } from "java:io.micronaut.graphql.security";
import { GraphQLWsConnectionInterceptor } from "java:io.micronaut.graphql.ws";
import { Authentication } from "java:io.micronaut.security.authentication";
import { Singleton } from "java:jakarta.inject";
import { List } from "java:java.util";
import type { JavaCollection, JavaMap } from "micronaut";
import { Tokens } from "./Tokens";
// end::imports[]

// tag::clazz[]
@Singleton
export class TokenRolesResolver implements GraphQLRolesResolver {

    constructor(private readonly tokens: Tokens) {
    }

    roles(request: GraphQLRequest, context: GraphQLContext): JavaCollection<string> | null {
        const payload = context.get<JavaMap<string, any> | null>(GraphQLWsConnectionInterceptor.CONNECTION_INIT_PAYLOAD_CONTEXT_KEY);
        const token = payload?.get("token");
        if (typeof token === "string") {
            const roles = this.tokens.roles(token); // <1>
            return roles === null ? null : List.of(...roles);
        }
        return request.getHttpRequest()?.getUserPrincipal(Authentication).map(user => user.getRoles()).orElse(null) ?? null;
    }
}
// end::clazz[]
