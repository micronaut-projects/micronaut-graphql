// tag::imports[]
import { GraphQLApi, Mutation } from "java:io.micronaut.graphql.annotation";
import { MediaType } from "java:io.micronaut.http";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { InputStream } from "java:java.io";
import { UploadInput } from "./UploadInput";
// end::imports[]
import { UploadStore } from "./UploadStore";

// tag::clazz[]
@GraphQLApi
export class UploadApi {
    // end::clazz[]

    constructor(private readonly files: UploadStore) {
    }

    // tag::clazz[]
    @Mutation
    @ExecuteOn(TaskExecutors.BLOCKING)
    upload(input: UploadInput): boolean {
        for (const upload of input.files) {
            const content = upload.getInputStream();
            try {
                this.store(upload.getFilename(), upload.getContentType().orElse(null), content);
            } finally {
                content.close();
            }
        }
        return true;
    }
    // end::clazz[]

    private store(name: string, contentType: MediaType | null, content: InputStream): void {
        const text = new TextDecoder().decode(Uint8Array.from(content.readAllBytes()));
        this.files.save(name, `${contentType?.getName() ?? ""}:${text}`);
    }
// tag::clazz[]
}
// end::clazz[]
