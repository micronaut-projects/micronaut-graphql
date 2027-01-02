// tag::imports[]
import { GraphQLApi } from "java:io.micronaut.graphql.annotation";
import type { int } from "micronaut";
import { Book } from "./Book";
import { ShelfContract } from "./ShelfContract";
// end::imports[]

// tag::clazz[]
@GraphQLApi
export class ShelfApi implements ShelfContract {

    shelf(limit: int | null): Book[] { // <1>
        const shelf = [new Book("3", "Provenance", 447, "leckie")];
        return limit === null ? shelf : shelf.slice(0, limit);
    }

    label(book: Book, upper: boolean | null): string {
        return upper ? book.title.toUpperCase() : book.title;
    }
}
// end::clazz[]
