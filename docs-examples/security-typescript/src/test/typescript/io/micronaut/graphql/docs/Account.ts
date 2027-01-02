// tag::imports[]
import { JsonProperty } from "java:com.fasterxml.jackson.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { RolesAllowed } from "java:jakarta.annotation.security";
import type { int } from "micronaut";
// end::imports[]

// tag::clazz[]
@Introspected
export class Account {
    constructor(
        readonly owner: string,
        private readonly amount: int | null
    ) {
    }

    @JsonProperty
    @RolesAllowed("ADMIN") // <1>
    get balance(): int | null {
        return this.amount;
    }
}
// end::clazz[]
