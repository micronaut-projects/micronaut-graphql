import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

/**
 * A film of the service.
 */
@Serdeable
export class Film {
    constructor(readonly title: string, readonly minutes: int) {
    }
}
