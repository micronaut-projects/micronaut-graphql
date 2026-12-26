// tag::imports[]
import { GraphQLDescription, GraphQLId } from "java:io.micronaut.graphql.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { LocalDate } from "java:java.time";
import { NullMarked } from "java:org.jspecify.annotations";
import type { long } from "micronaut";
import { Genre } from "./Genre";
// end::imports[]

// tag::clazz[]
@Serdeable
@NullMarked
@GraphQLDescription("A published book")
export class Book {
    constructor(
        @GraphQLId readonly id: string,
        readonly title: string,
        readonly genre: Genre | null,
        readonly published: LocalDate | null,
        readonly sold: long
    ) {
    }
}
// end::clazz[]
