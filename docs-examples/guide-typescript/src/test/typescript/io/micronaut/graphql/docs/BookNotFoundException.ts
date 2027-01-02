// tag::clazz[]
export class BookNotFoundException extends Error {
    constructor(readonly id: string) {
        super(`No book ${id}`);
    }
}
// end::clazz[]
