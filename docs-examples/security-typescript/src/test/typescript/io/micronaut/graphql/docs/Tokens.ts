import { Singleton } from "java:jakarta.inject";

@Singleton
export class Tokens {
    private readonly rolesByToken = new Map([["token-root", ["ADMIN"]], ["token-alice", ["USER"]]]);
    private readonly users = new Map([["token-root", "root"], ["token-alice", "alice"]]);

    roles(token: string): string[] | null {
        return this.rolesByToken.get(token) ?? null;
    }

    /**
     * @param token a token, if any
     * @returns the name of the user whose token it is, if any
     */
    user(token: string | null): string | null {
        return token === null ? null : this.users.get(token) ?? null;
    }
}
