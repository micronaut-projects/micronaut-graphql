// tag::imports[]
import { GraphQLApi, Query } from "java:io.micronaut.graphql.annotation";
import { Secured } from "java:io.micronaut.security.annotation";
import { SecurityRule } from "java:io.micronaut.security.rules";
import { RolesAllowed } from "java:jakarta.annotation.security";
import type { int } from "micronaut";
import { AccountRepository } from "./AccountRepository";
// end::imports[]

// tag::clazz[]
@GraphQLApi
@Secured(SecurityRule.IS_AUTHENTICATED) // <1>
export class AccountApi {

    constructor(private readonly accountRepository: AccountRepository) {
    }

    @Query
    @Secured(SecurityRule.IS_ANONYMOUS) // <2>
    hello(): string {
        return "world";
    }

    @Query
    @RolesAllowed("ADMIN") // <3>
    accounts(): int | null {
        return this.accountRepository.count();
    }
}
// end::clazz[]
