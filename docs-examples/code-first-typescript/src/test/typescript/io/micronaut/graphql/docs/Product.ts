// tag::imports[]
import { Introspected } from "java:io.micronaut.core.annotation";
import { GraphQLDirective, GraphQLId } from "java:io.micronaut.graphql.annotation";
import { NullMarked } from "java:org.jspecify.annotations";
// end::imports[]

// tag::clazz[]
@Introspected
@NullMarked
@GraphQLDirective('@key(fields: "id")')
export class Product {
    constructor(@GraphQLId readonly id: string, readonly name: string) {
    }
}
// end::clazz[]
