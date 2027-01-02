// tag::imports[]
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";
// end::imports[]

// tag::clazz[]
@Serdeable
export class BookInput {
    constructor(readonly title: string, readonly pages: int, readonly authorId: string) {
    }
}
// end::clazz[]
