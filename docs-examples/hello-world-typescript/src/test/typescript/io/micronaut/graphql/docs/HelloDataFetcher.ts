// tag::imports[]
import { DataFetcher, DataFetchingEnvironment } from "java:graphql.schema";
import { Singleton } from "java:jakarta.inject";
// end::imports[]

// tag::clazz[]
@Singleton
export class HelloDataFetcher implements DataFetcher<string> {

    get(env: DataFetchingEnvironment): string {
        const name = env.getArgument<string>("name")?.trim() || "World";
        return `Hello ${name}!`;
    }
}
// end::clazz[]
