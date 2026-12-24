// tag::imports[]
import { Requires } from "java:io.micronaut.context.annotation";
import { DataLoaderRegistrar, GraphQLRequest } from "java:io.micronaut.graphql";
import { Singleton } from "java:jakarta.inject";
import { Arrays } from "java:java.util";
import { DataLoaderFactory, DataLoaderRegistry } from "java:org.dataloader";
import { Author } from "./Author";
// end::imports[]

@Requires({ property: "spec.name", value: "AuthorDataLoaderRegistrarTest" })
// tag::clazz[]
@Singleton
export class AuthorDataLoaderRegistrar implements DataLoaderRegistrar.Required {

    private static readonly AUTHORS = new Map([
        ["banks", new Author("banks", "Iain M. Banks")],
        ["leckie", new Author("leckie", "Ann Leckie")]
    ]);

    registerDataLoaders(registry: DataLoaderRegistry, request: GraphQLRequest): void {
        registry.register("authorById", DataLoaderFactory.newDataLoader<string, Author | null>(async ids =>
            Arrays.asList(...Array.from(ids, id => AuthorDataLoaderRegistrar.AUTHORS.get(id) ?? null))));
    }
}
// end::clazz[]
