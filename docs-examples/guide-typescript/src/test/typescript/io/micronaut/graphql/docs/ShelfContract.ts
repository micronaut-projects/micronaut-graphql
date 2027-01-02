// tag::imports[]
import { AllowsReflection } from "java:io.micronaut.core.annotation";
import { Argument, Field, Query, Source } from "java:io.micronaut.graphql.annotation";
import { type int, provided } from "micronaut";
import { Book } from "./Book";
// end::imports[]

// tag::clazz[]
@AllowsReflection
export abstract class ShelfContract {

    @Query
    shelf(@Argument("first") limit: int | null): Book[] {
        return provided();
    }

    @Field
    label(@Source book: Book, upper: boolean | null): string {
        return provided();
    }
}
// end::clazz[]
