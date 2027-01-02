// tag::clazz[]
import { MutableHttpRequest } from "java:io.micronaut.http";
import { ClientFilter, RequestFilter } from "java:io.micronaut.http.annotation";
import { Branch } from "./Branch";

@Branch
@ClientFilter
export class BranchFilter {

    @RequestFilter
    addBranch(request: MutableHttpRequest<any>): void {
        request.header("X-Branch", "central");
    }
}
// end::clazz[]
