// tag::clazz[]
import { GraphQLClient, GraphQLOperation } from "java:io.micronaut.graphql.client.annotation";
import { provided } from "micronaut";
import { Book } from "./Book";
import { Branch } from "./Branch";
import { BranchClientConfiguration } from "./BranchClientConfiguration";

@Branch // <1>
@GraphQLClient({ value: "library", configuration: BranchClientConfiguration }) // <2>
export abstract class BranchLibraryClient {

    @GraphQLOperation("{ books { id title pages } }")
    books(): Promise<Book[]> {
        return provided();
    }
}
// end::clazz[]
