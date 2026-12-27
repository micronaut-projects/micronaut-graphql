import { OneObject } from "java:io.micronaut.context.typescript";
import { HttpRequest } from "java:io.micronaut.http";
import { RequestFilter, ServerFilter } from "java:io.micronaut.http.annotation";
import type { int } from "micronaut";

/**
 * Counts the requests that reach the service with the header of the filter.
 */
@ServerFilter("/graphql")
@OneObject
export class BranchRecorder {
    private count = 0;

    @RequestFilter
    record(request: HttpRequest<any>): void {
        if (request.getHeaders().get("X-Branch") === "central") {
            this.count++;
        }
    }

    requests(): int {
        return this.count;
    }
}
