// tag::imports[]
import { Serdeable } from "java:io.micronaut.serde.annotation";
// end::imports[]

// tag::clazz[]
@Serdeable
export class Team {
    constructor(readonly name: string) {
    }
}
// end::clazz[]
