// tag::clazz[]
export class InvalidBookException extends Error {
    constructor(readonly violations: string[]) {
        super(violations.join(", "));
    }
}
// end::clazz[]
