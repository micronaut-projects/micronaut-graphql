// tag::imports[]
import { GraphQL } from "java:graphql";
import { RuntimeWiring, SchemaGenerator, SchemaParser, TypeDefinitionRegistry, TypeRuntimeWiring } from "java:graphql.schema.idl";
import { Bean, Factory, Replaces, Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { ResourceResolver } from "java:io.micronaut.core.io";
import { GraphQLUploadScalar } from "java:io.micronaut.graphql";
import { MediaType } from "java:io.micronaut.http";
import { CompletedFileUpload } from "java:io.micronaut.http.multipart";
import { Singleton } from "java:jakarta.inject";
import { InputStream } from "java:java.io";
import type { JavaList, JavaMap } from "micronaut";
import { GraphQLFactory } from "./GraphQLFactory";
// end::imports[]

@Factory
@OneObject
@Requires({ property: "spec.name", value: "UploadTest" })
export class UploadFactory {

    private readonly storedFiles = new Map<string, string>();

    @Bean
    @Singleton
    @Replaces({ value: GraphQL, factory: GraphQLFactory })
    graphQL(resourceResolver: ResourceResolver): GraphQL {
        const schemaParser = new SchemaParser();
        const typeRegistry = new TypeDefinitionRegistry();
        for (const schema of ["classpath:schema.graphqls", "classpath:upload.graphqls"]) {
            typeRegistry.merge(schemaParser.parse(resourceResolver.getResourceAsStream(schema).get()));
        }

        // tag::wiring[]
        const runtimeWiring = RuntimeWiring.newRuntimeWiring()
            .scalar(GraphQLUploadScalar.UPLOAD)
            .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                .dataFetcher("upload", env => {
                    const input = env.getArgument<JavaMap<string, JavaList<CompletedFileUpload>>>("input")!;
                    for (const upload of input.get("files")!) {
                        const content = upload.getInputStream();
                        try {
                            this.store(upload.getFilename(), upload.getContentType().orElse(null), content);
                        } finally {
                            content.close();
                        }
                    }
                    return true;
                }))
            .build();
        // end::wiring[]

        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(typeRegistry, runtimeWiring)).build();
    }

    /**
     * @param name the name of a file
     * @returns the content type and the content of the file, if it was stored
     */
    stored(name: string): string | null {
        return this.storedFiles.get(name) ?? null;
    }

    private store(name: string, contentType: MediaType | null, content: InputStream): void {
        const text = new TextDecoder().decode(Uint8Array.from(content.readAllBytes()));
        this.storedFiles.set(name, `${contentType?.getName() ?? ""}:${text}`);
    }
}
