import { OneObject } from "java:io.micronaut.context.typescript";
import { GraphQLApi, Mutation, Query, Subscription } from "java:io.micronaut.graphql.annotation";
import { IllegalStateException } from "java:java.lang";
import type { int } from "micronaut";
import { Book } from "./Book";
import { BookInput } from "./BookInput";
import { Film } from "./Film";

/**
 * The service that the examples of the client call.
 */
@GraphQLApi
@OneObject
export class LibraryApi {
    private readonly library = [
        new Book("1", "Excession", 451),
        new Book("2", "Ancillary Justice", 386)
    ];

    @Query
    books(): Book[] {
        return this.library;
    }

    @Query
    book(id: string): Book | null {
        return this.library.find(book => book.id === id) ?? null;
    }

    @Query
    closed(): string | null {
        throw new IllegalStateException("The library is closed");
    }

    @Query
    items(): object[] {
        return [new Book("1", "Excession", 451), new Film("Alien", 117)];
    }

    @Mutation
    addBook(input: BookInput): Book {
        const book = new Book(String(this.library.length + 1), input.title, input.pages);
        this.library.push(book);
        return book;
    }

    @Subscription
    async *ticks(count: int): AsyncGenerator<int> {
        for (let tick = 1; tick <= count; tick++) {
            yield tick;
        }
    }
}
