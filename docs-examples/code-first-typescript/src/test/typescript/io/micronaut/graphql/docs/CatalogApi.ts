// tag::imports[]
import {
    Argument, Batched, ContextValue, Field, GraphQLApi, GraphQLDeprecated, GraphQLDescription, GraphQLId, Mutation, Query, Source
} from "java:io.micronaut.graphql.annotation";
import { Connection, DataConnections } from "java:io.micronaut.graphql.pagination";
import { IllegalArgumentException } from "java:java.lang";
import { NullMarked } from "java:org.jspecify.annotations";
import type { int } from "micronaut";
import { Book } from "./Book";
import { BookInput } from "./BookInput";
import { BookRepository } from "./BookRepository";
import { Genre } from "./Genre";
// end::imports[]
// the novels resolver, which the quick start leaves out, returns the novels of a later section
import { Novel } from "./Novel";

// tag::clazz[]
@GraphQLApi
@NullMarked
export class CatalogApi {

    constructor(private readonly bookRepository: BookRepository) {
    }

    @Query
    @GraphQLDescription("Lists the books, of one genre if given")
    books(genre: Genre | null): Book[] {
        return this.bookRepository.findAll().filter(book => genre === null || book.genre === genre);
    }

    @Query
    book(@GraphQLId id: string): Book | null {
        return this.bookRepository.findById(id);
    }

    // tag::page[]
    @Query
    bookPage(first: int | null, after: string | null): Connection<Book> {
        const pageable = DataConnections.pageable(first, after);
        return DataConnections.of(this.bookRepository.findPage(pageable));
    }
    // end::page[]

    @Mutation
    addBook(input: BookInput): Book {
        return this.bookRepository.save(input.title, input.genre);
    }

    @Field
    summary(@Source book: Book): string {
        return `${book.title} (${book.sold} sold)`;
    }
    // end::clazz[]

    // tag::features[]
    @Query
    @GraphQLDeprecated("Use books instead")
    recentBooks(@Argument({ defaultValue: "2" }) limit: int, @ContextValue tenant: string | null): Book[] {
        if (limit < 0) {
            throw new IllegalArgumentException("limit cannot be negative");
        }
        return this.bookRepository.findAll().slice(0, limit);
    }

    @Field({ type: "Book" })
    label(@Source book: Book): string {
        return book.title;
    }
    // end::features[]

    // tag::batched[]
    @Field
    @Batched({ maxBatchSize: 50 })
    salesRank(@Source books: Book[]): int[] {
        const bySales = this.bookRepository.findAll()
            .toSorted((one, other) => other.sold - one.sold)
            .map(book => book.id);
        return books.map(book => bySales.indexOf(book.id) + 1);
    }
    // end::batched[]

    @Query
    novels(): Novel[] {
        return [new Novel("Dune")];
    }
// tag::clazz[]
}
// end::clazz[]
