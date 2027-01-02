// tag::imports[]
import { GraphQLApi, GraphQLDirectiveDefinition, GraphQLId, Query } from "java:io.micronaut.graphql.annotation";
import { NullMarked } from "java:org.jspecify.annotations";
import { Product } from "./Product";
// end::imports[]

// tag::clazz[]
@GraphQLApi
@NullMarked
@GraphQLDirectiveDefinition("directive @key(fields: String!) repeatable on OBJECT | INTERFACE")
export class ProductApi {
    private readonly products = new Map([["1", new Product("1", "Kettle")]]);

    @Query
    product(@GraphQLId id: string): Product | null {
        return this.products.get(id) ?? null;
    }
}
// end::clazz[]
