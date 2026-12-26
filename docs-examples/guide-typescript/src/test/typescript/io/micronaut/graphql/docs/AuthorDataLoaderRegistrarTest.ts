import { Property } from "java:io.micronaut.context.annotation";
import { GraphQLRequest } from "java:io.micronaut.graphql";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { DataLoaderRegistry } from "java:org.dataloader";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { Author } from "./Author";
import { AuthorDataLoaderRegistrar } from "./AuthorDataLoaderRegistrar";

@MicronautTest
@Property({ name: "spec.name", value: "AuthorDataLoaderRegistrarTest" })
export class AuthorDataLoaderRegistrarTest {

    @Inject
    private registrar!: AuthorDataLoaderRegistrar;

    @Test
    async loadsAuthorsFromRegistrar(): Promise<void> {
        const registry = new DataLoaderRegistry();
        this.registrar.registerDataLoaders(registry, GraphQLRequest.builder("{}").build());

        const future = registry.getDataLoader<string, Author>("authorById")!.load("banks");
        registry.dispatchAllWithCount();

        Assertions.assertEquals("Iain M. Banks", (await future).name);
    }

    @Test
    async anUnknownIdLeavesTheOthersOfTheBatch(): Promise<void> {
        const registry = new DataLoaderRegistry();
        this.registrar.registerDataLoaders(registry, GraphQLRequest.builder("{}").build());

        const loader = registry.getDataLoader<string, Author | null>("authorById")!;
        const known = loader.load("leckie");
        const unknown = loader.load("nobody");
        registry.dispatchAllWithCount();

        Assertions.assertEquals("Ann Leckie", (await known)?.name);
        Assertions.assertNull(await unknown);
    }

    @Test
    async aBatchOfOnlyAnUnknownIdHasNoAuthor(): Promise<void> {
        const registry = new DataLoaderRegistry();
        this.registrar.registerDataLoaders(registry, GraphQLRequest.builder("{}").build());

        const unknown = registry.getDataLoader<string, Author | null>("authorById")!.load("nobody");
        registry.dispatchAllWithCount();

        Assertions.assertNull(await unknown);
    }
}
