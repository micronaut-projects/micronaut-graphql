// tag::imports[]
import { Serdeable } from "java:io.micronaut.serde.annotation";
// end::imports[]

// tag::clazz[]
@Serdeable
export class Author {
    constructor(readonly id: string, readonly name: string) {
    }
}
// end::clazz[]
