import { Body, Controller, Post } from "java:io.micronaut.http.annotation";
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { long } from "micronaut";

@Serdeable
export class EditionVariables {
    constructor(readonly after: long) {
    }
}

@Serdeable
export class EditionData {
    constructor(readonly nextEdition: long) {
    }
}

@Serdeable
export class EditionResponse {
    constructor(readonly data: EditionData) {
    }
}

/**
 * A service whose DateTime is a number of seconds: the next edition is a day later. A text fails the request.
 */
@Controller("/editions/graphql")
export class EditionController {

    @Post
    nextEdition(@Body("variables") variables: EditionVariables): EditionResponse {
        return new EditionResponse(new EditionData(variables.after + 86_400));
    }
}
