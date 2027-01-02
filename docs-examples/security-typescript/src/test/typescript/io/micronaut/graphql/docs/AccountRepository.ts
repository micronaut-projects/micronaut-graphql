import { Singleton } from "java:jakarta.inject";
import type { int } from "micronaut";
import { Account } from "./Account";

@Singleton
export class AccountRepository {

    count(): int {
        return 42;
    }

    findByOwner(owner: string): Account {
        return new Account(owner, 100);
    }
}
