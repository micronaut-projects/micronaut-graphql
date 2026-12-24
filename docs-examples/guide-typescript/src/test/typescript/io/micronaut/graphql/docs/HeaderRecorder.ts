import { ExecutionResult } from "java:graphql";
import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { GraphQLInterceptor, GraphQLRequest } from "java:io.micronaut.graphql";
import { Singleton } from "java:jakarta.inject";
import type { JavaFuture } from "micronaut";

/**
 * Keeps the headers of the last request that the examples send.
 */
@Requires({ property: "spec.name", value: "BookHttpTest" })
@Singleton
@OneObject
export class HeaderRecorder implements GraphQLInterceptor.Required {
    private headers = "";

    intercept(request: GraphQLRequest, chain: GraphQLInterceptor.Chain): JavaFuture<ExecutionResult> {
        const headers = request.getHttpRequest()?.getHeaders();
        this.headers = ["X-Request-Id", "Accept-Language"]
            .filter(name => headers?.contains(name))
            .map(name => `${name}=${headers!.get(name)}`)
            .join(",");
        return chain.proceed(request);
    }

    lastHeaders(): string {
        return this.headers;
    }
}
