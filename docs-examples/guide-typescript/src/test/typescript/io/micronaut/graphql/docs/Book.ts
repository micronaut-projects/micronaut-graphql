// tag::imports[]
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";
// end::imports[]

// tag::clazz[]
@Serdeable
export class Book {
    constructor(
        readonly id: string,
        readonly title: string,
        readonly pages: int,
        readonly authorId: string
    ) {
    }
}
// end::clazz[]
