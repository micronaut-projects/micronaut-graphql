// tag::imports[]
import { GraphQLContext } from "java:graphql";
import { Requires } from "java:io.micronaut.context.annotation";
import { GraphQLWsConnectionInterceptor } from "java:io.micronaut.graphql.ws";
import { HttpStatus } from "java:io.micronaut.http";
import { HttpStatusException } from "java:io.micronaut.http.exceptions";
import { WebSocketSession } from "java:io.micronaut.websocket";
import { Singleton } from "java:jakarta.inject";
import { Map } from "java:java.util";
import type { JavaMap } from "micronaut";
import { TokenValidator } from "./TokenValidator";
// end::imports[]

@Requires({ property: "spec.name", value: "TokenInterceptorTest" })
// tag::clazz[]
@Singleton
export class TokenInterceptor implements GraphQLWsConnectionInterceptor.Required {

    constructor(private readonly validator: TokenValidator) {
    }

    async *onConnectionInit(payload: JavaMap<string, any>, session: WebSocketSession, context: GraphQLContext): AsyncGenerator<JavaMap<string, any>> {
        const authentication = await this.validator.validate(payload.get("token")); // <1>
        if (authentication === null) {
            throw new HttpStatusException(HttpStatus.UNAUTHORIZED, "Invalid token"); // <2>
        }
        context.put(GraphQLWsConnectionInterceptor.PRINCIPAL_CONTEXT_KEY, authentication); // <3>
        yield Map.of<string, any>(); // <4>
    }
}
// end::clazz[]
