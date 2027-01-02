// tag::imports[]
import { GraphQLApi, Query } from "java:io.micronaut.graphql.annotation";
import { Authentication } from "java:io.micronaut.security.authentication";
import { Principal } from "java:java.security";
import { Account } from "./Account";
import { AccountRepository } from "./AccountRepository";
// end::imports[]

@GraphQLApi
export class UserApi {

    constructor(private readonly accountRepository: AccountRepository) {
    }

    // tag::user[]
    @Query
    account(authentication: Authentication): Account { // <1>
        return this.accountRepository.findByOwner(authentication.getName());
    }

    @Query
    greeting(authentication: Authentication | null): string { // <2>
        return authentication === null ? "Hello" : `Hello ${authentication.getName()}`;
    }
    // end::user[]

    // tag::me[]
    @Query
    me(authentication: Authentication): string { // over graphql-ws, the user of the token that TokenInterceptor validated
        return authentication.getName();
    }
    // end::me[]

    @Query
    whoami(principal: Principal): string {
        return principal.getName();
    }
}
