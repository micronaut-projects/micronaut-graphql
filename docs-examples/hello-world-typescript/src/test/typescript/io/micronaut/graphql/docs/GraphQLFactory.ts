// tag::imports[]
import { GraphQL } from "java:graphql";
import { RuntimeWiring, SchemaGenerator, SchemaParser, TypeDefinitionRegistry } from "java:graphql.schema.idl";
import { Bean, Factory } from "java:io.micronaut.context.annotation";
import { ResourceResolver } from "java:io.micronaut.core.io";
import { Singleton } from "java:jakarta.inject";
import { HelloDataFetcher } from "./HelloDataFetcher";
// end::imports[]

// tag::clazz[]
@Factory // <1>
export class GraphQLFactory {

    @Bean
    @Singleton
    graphQL(resourceResolver: ResourceResolver, helloDataFetcher: HelloDataFetcher): GraphQL { // <2>

        const schemaParser = new SchemaParser();
        const schemaGenerator = new SchemaGenerator();

        // Parse the schema.
        const typeRegistry = new TypeDefinitionRegistry();
        typeRegistry.merge(schemaParser.parse(
            resourceResolver.getResourceAsStream("classpath:schema.graphqls").get()));

        // Create the runtime wiring.
        const runtimeWiring = RuntimeWiring.newRuntimeWiring()
            .type("Query", typeWiring => typeWiring
                .dataFetcher("hello", helloDataFetcher))
            .build();

        // Create the executable schema.
        const graphQLSchema = schemaGenerator.makeExecutableSchema(typeRegistry, runtimeWiring);

        // Return the GraphQL bean.
        return GraphQL.newGraphQL(graphQLSchema).build();
    }
}
// end::clazz[]
