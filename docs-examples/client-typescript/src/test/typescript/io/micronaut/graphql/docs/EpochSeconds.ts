// tag::imports[]
import { JsonCreator, JsonValue } from "java:com.fasterxml.jackson.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Instant } from "java:java.time";
import type { long } from "micronaut";
// end::imports[]

// tag::clazz[]
@Serdeable
export class EpochSeconds {

    constructor(readonly instant: Instant) {
    }

    @JsonCreator
    static of(seconds: long): EpochSeconds { // <1>
        return new EpochSeconds(Instant.ofEpochSecond(seconds));
    }

    @JsonValue
    seconds(): long { // <2>
        return this.instant.getEpochSecond();
    }
}
// end::clazz[]
