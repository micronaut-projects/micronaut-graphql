// tag::imports[]
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { NullMarked } from "java:org.jspecify.annotations";
import { Genre } from "./Genre";
// end::imports[]

// tag::clazz[]
@Serdeable
@NullMarked
export class BookInput {
    constructor(readonly title: string, readonly genre: Genre | null) {
    }
}
// end::clazz[]
