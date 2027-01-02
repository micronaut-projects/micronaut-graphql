// tag::imports[]
import { JsonTypeInfo, JsonTypeName } from "java:com.fasterxml.jackson.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";
// end::imports[]

// tag::clazz[]
@JsonTypeInfo({ use: JsonTypeInfo.Id.NAME, property: "__typename" }) // <1>
@Serdeable
export abstract class Item {
}

@JsonTypeName("Book") // <2>
@Serdeable
export class BookItem extends Item {
    constructor(readonly title: string, readonly pages: int) {
        super();
    }
}

@JsonTypeName("Film")
@Serdeable
export class FilmItem extends Item {
    constructor(readonly title: string, readonly minutes: int) {
        super();
    }
}
// end::clazz[]
