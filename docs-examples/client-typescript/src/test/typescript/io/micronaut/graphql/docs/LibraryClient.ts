// tag::imports[]
import { GraphQLResponse } from "java:io.micronaut.graphql.client";
import { GraphQLClient, GraphQLOperation, GraphQLPath, GraphQLVariable } from "java:io.micronaut.graphql.client.annotation";
import { type int, provided } from "micronaut";
import { Book } from "./Book";
import { BookInput } from "./BookInput";
// end::imports[]

// tag::clazz[]
@GraphQLClient("library") // <1>
export abstract class LibraryClient {

    @GraphQLOperation("{ books { id title pages } }") // <2>
    books(): Promise<Book[]> {
        return provided();
    }

    @GraphQLOperation("query ($id: ID!) { book(id: $id) { id title pages } }") // <3>
    book(id: string): Promise<Book | null> {
        return provided();
    }
// end::clazz[]

    // tag::document[]
    @GraphQLOperation({ documentName: "bookById" }) // <1>
    bookById(@GraphQLVariable("id") bookId: string): Promise<Book | null> { // <2>
        return provided();
    }
    // end::document[]

    // tag::path[]
    @GraphQLOperation("query ($id: ID!) { book(id: $id) { title } }")
    @GraphQLPath("book.title")
    title(id: string): Promise<string | null> {
        return provided();
    }
    // end::path[]

    // tag::mutation[]
    @GraphQLOperation("mutation ($input: BookInput!) { addBook(input: $input) { id title pages } }")
    addBook(input: BookInput): Promise<Book> {
        return provided();
    }
    // end::mutation[]

    // tag::response[]
    @GraphQLOperation("{ closed books { id title pages } }")
    @GraphQLPath("books")
    booksOfClosedLibraryOrFail(): Promise<Book[]> { // <1>
        return provided();
    }

    @GraphQLOperation("{ closed books { id title pages } }")
    @GraphQLPath("books")
    booksOfClosedLibrary(): Promise<GraphQLResponse<Book[]>> { // <2>
        return provided();
    }
    // end::response[]

    // tag::async[]
    @GraphQLOperation("{ books { id title pages } }")
    booksAsync(): Promise<Book[]> {
        return provided();
    }
    // end::async[]

    // tag::subscription[]
    @GraphQLOperation("subscription ($count: Int!) { ticks(count: $count) }")
    ticks(count: int): AsyncIterable<int> {
        return provided();
    }
    // end::subscription[]
// tag::clazz[]
}
// end::clazz[]
