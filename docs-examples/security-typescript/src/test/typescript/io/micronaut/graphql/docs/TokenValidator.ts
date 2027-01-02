import { Authentication } from "java:io.micronaut.security.authentication";

export interface TokenValidator {

    validate(token: string): Promise<Authentication | null>;
}
