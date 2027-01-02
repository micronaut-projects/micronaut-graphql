// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { Batched, Field, GraphQLApi, Mutation, Query, Source } from "java:io.micronaut.graphql.annotation";
import { IllegalArgumentException } from "java:java.lang";
import type { int } from "micronaut";
import { Author } from "./Author";
import { Book } from "./Book";
import { BookInput } from "./BookInput";
// end::imports[]
import { BookNotFoundException } from "./BookNotFoundException";
import { BookPatch } from "./BookPatch";

// tag::clazz[]
@GraphQLApi // <1>
@OneObject
export class LibraryApi {

    private readonly authors = new Map([
        ["banks", new Author("banks", "Iain M. Banks")],
        ["leckie", new Author("leckie", "Ann Leckie")]
    ]);

    private readonly booksById = new Map([
        ["1", new Book("1", "Excession", 451, "banks")],
        ["2", new Book("2", "Ancillary Justice", 386, "leckie")]
    ]);

    private lastId = 2;

    @Query // <2>
    books(first: int | null): Book[] {
        if (first !== null && first < 0) {
            throw new IllegalArgumentException("first cannot be negative");
        }
        return [...this.booksById.values()].slice(0, first ?? undefined);
    }

    @Query
    book(id: string): Book | null {
        return this.booksById.get(id) ?? null;
    }

    @Mutation
    addBook(input: BookInput): Book { // <3>
        if (!this.authors.has(input.authorId)) {
            throw new IllegalArgumentException(`No author has the id ${input.authorId}`);
        }
        const book = new Book(String(++this.lastId), input.title, input.pages, input.authorId);
        this.booksById.set(book.id, book);
        return book;
    }

    @Field // <4>
    @Batched
    author(@Source books: Book[]): Author[] {
        return books.map(book => this.authors.get(book.authorId)!);
    }
    // end::clazz[]

    // tag::patch[]
    @Mutation
    updateBook(id: string, patch: BookPatch): Book {
        if (patch.title.isNull() || patch.pages.isNull()) {
            throw new IllegalArgumentException("A book's title and pages cannot be null: omit them to keep them");
        }
        const book = this.booksById.get(id);
        if (!book) {
            throw new BookNotFoundException(id);
        }
        const updated = new Book(id,
            patch.title.orElse(book.title)!, // an omitted value keeps the current one
            patch.pages.orElse(book.pages)!,
            book.authorId);
        this.booksById.set(id, updated);
        return updated;
    }
    // end::patch[]
// tag::clazz[]
}
// end::clazz[]
