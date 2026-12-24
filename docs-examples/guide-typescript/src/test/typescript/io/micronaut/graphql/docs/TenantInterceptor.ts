// tag::imports[]
import { ExecutionResult } from "java:graphql";
import { Requires } from "java:io.micronaut.context.annotation";
import { GraphQLInterceptor, GraphQLRequest } from "java:io.micronaut.graphql";
import { HttpStatus } from "java:io.micronaut.http";
import { HttpStatusException } from "java:io.micronaut.http.exceptions";
import { Singleton } from "java:jakarta.inject";
import { Map as JavaMap } from "java:java.util";
import type { JavaFuture } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "TenantInterceptorTest" })
// tag::clazz[]
@Singleton
export class TenantInterceptor implements GraphQLInterceptor.Required {

    intercept(request: GraphQLRequest, chain: GraphQLInterceptor.Chain): JavaFuture<ExecutionResult> {
        const tenant = request.getExtensions().get("tenant");
        if (tenant === null) {
            throw new HttpStatusException(HttpStatus.BAD_REQUEST, "A tenant is required");
        }
        request.configureExecutionInput(input => input.graphQLContext(JavaMap.of("tenant", tenant)));
        return chain.proceed(request);
    }
}
// end::clazz[]
