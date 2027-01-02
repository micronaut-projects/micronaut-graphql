// tag::imports[]
import { Serdeable } from "java:io.micronaut.serde.annotation";
// end::imports[]

// tag::clazz[]
@Serdeable
export class Hero {
    constructor(readonly name: string, readonly team: string) {
    }
}
// end::clazz[]
