import { Property } from "java:io.micronaut.context.annotation";
import { HttpRequest, MediaType } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MultipartBody } from "java:io.micronaut.http.client.multipart";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { UploadFactory } from "./UploadFactory";

@MicronautTest
@Property({ name: "spec.name", value: "UploadTest" })
@Property({ name: "graphql.http.multipart.enabled", value: "true" })
export class UploadTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Inject
    private uploads!: UploadFactory;

    @Test
    async aMultipartRequestUploadsAFile(): Promise<void> {
        const body = MultipartBody.builder()
            .addPart("operations", '{"query":"mutation ($input: UploadInput!) { upload(input: $input) }","variables":{"input":{"files":[null]}}}')
            .addPart("map", '{"0":["variables.input.files.0"]}')
            .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, new TextEncoder().encode("hello"))
            .build();

        const response = await this.client.retrieve(HttpRequest.POST("/graphql", body)
            .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
            .header("GraphQL-Require-Preflight", "true"));

        Assertions.assertEquals('{"data":{"upload":true}}', response);
        Assertions.assertEquals("text/plain:hello", this.uploads.stored("upload.txt"));
    }
}
