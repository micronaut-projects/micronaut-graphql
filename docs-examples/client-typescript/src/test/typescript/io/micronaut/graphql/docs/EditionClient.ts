// tag::imports[]
import { GraphQLClient, GraphQLOperation } from "java:io.micronaut.graphql.client.annotation";
import { provided } from "micronaut";
import { EpochSeconds } from "./EpochSeconds";
// end::imports[]

// tag::clazz[]
@GraphQLClient({ value: "library", path: "/editions/graphql", schema: "editions.graphqls" })
export abstract class EditionClient {

    @GraphQLOperation("query ($after: DateTime!) { nextEdition(after: $after) }")
    nextEdition(after: EpochSeconds): Promise<EpochSeconds> {
        return provided();
    }
}
// end::clazz[]
