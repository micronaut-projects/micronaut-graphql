// tag::imports[]
import { GraphQLClient, GraphQLOperation } from "java:io.micronaut.graphql.client.annotation";
import { provided } from "micronaut";
import { Item } from "./Item";
// end::imports[]

// tag::clazz[]
@GraphQLClient("library")
export abstract class ItemClient {

    @GraphQLOperation("{ items { ... on Book { title pages } ... on Film { title minutes } } }")
    items(): Promise<Item[]> {
        return provided();
    }
}
// end::clazz[]
