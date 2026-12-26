// tag::imports[]
import { Introspected } from "java:io.micronaut.core.annotation";
import { CompletedFileUpload } from "java:io.micronaut.http.multipart";
// end::imports[]

// tag::clazz[]
@Introspected
export class UploadInput {
    constructor(readonly files: CompletedFileUpload[]) {
    }
}
// end::clazz[]
