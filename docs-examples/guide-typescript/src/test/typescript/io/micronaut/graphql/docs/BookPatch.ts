// tag::imports[]
import { InputValue } from "java:io.micronaut.graphql";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";
// end::imports[]

// tag::clazz[]
@Serdeable
export class BookPatch {
    constructor(readonly title: InputValue<string>, readonly pages: InputValue<int>) {
    }
}
// end::clazz[]
