// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { Page, Pageable } from "java:io.micronaut.data.model";
import { Singleton } from "java:jakarta.inject";
import { LocalDate } from "java:java.time";
import { Book } from "./Book";
import { Genre } from "./Genre";
// end::imports[]

// tag::clazz[]
/**
 * The books of the examples, in memory, as a Micronaut Data repository would give them.
 */
@Singleton
@OneObject
export class BookRepository {
    private readonly books = [
        new Book("1", "Excession", Genre.SCIENCE_FICTION, LocalDate.of(1996, 1, 1), 120_000),
        new Book("2", "Wolf Hall", Genre.HISTORY, LocalDate.of(2009, 4, 30), 900_000),
        new Book("3", "Ancillary Justice", Genre.SCIENCE_FICTION, LocalDate.of(2013, 10, 1), 300_000)
    ];

    findAll(): Book[] {
        return this.books;
    }

    findById(id: string): Book | null {
        return this.books.find(book => book.id === id) ?? null;
    }

    findPage(pageable: Pageable): Page<Book> {
        // a cursor past the end gives an empty page
        const offset = pageable.getOffset();
        return Page.of(this.books.slice(offset, offset + pageable.getSize()), pageable, this.books.length);
    }

    save(title: string, genre: Genre | null): Book {
        const book = new Book(String(this.books.length + 1), title, genre, null, 0);
        this.books.push(book);
        return book;
    }
}
// end::clazz[]
